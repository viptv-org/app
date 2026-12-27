@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import kotlinx.cinterop.CValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import org.viptv.app.features.player.SessionPlayer
import platform.AVFoundation.*
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSURL

internal class AVSessionPlayer private constructor(private val input: PlaybackInput, private val player: AVPlayer, private val video: AVPlayerLayer, private val owned: AVOwnedPlayer,
    private val picture: PlayerPicture, private val signal: ExternalPlaybackSignal, parent: CoroutineScope, private val observe: (PlayerFact) -> Unit) : SessionPlayer, OwnedPlayer by owned {
    constructor(input: PlaybackInput, player: AVPlayer, video: AVPlayerLayer, picture: PlayerPicture, signal: ExternalPlaybackSignal, parent: CoroutineScope,
        observe: (PlayerFact) -> Unit) : this(input, player, video, AVOwnedPlayer(player, input, video), picture, signal, parent, observe)

    val captions = AVCaptionLayer()
    private val scope = CoroutineScope(parent.coroutineContext + Job(parent.coroutineContext[Job]))
    private val embeddedCaptions = AVEmbeddedCaptions(captions) { input.subtitleSync.requests.value.timing.manualUs ?: 0L }
    private val subtitles = AVProviderSubtitles(player, input, scope, captions, embeddedCaptions::resetTiming, ::report)
    private val center = NSNotificationCenter.defaultCenter
    private var tokens = emptyList<Any>()
    private var timeObserver: Any? = null
    private var changes = emptyList<KeyValueObservation>()
    private var appliedInitialSeek = false
    private var seeks = 0
    private var seeking = false
    private var presented = false
    private var initialTracksRefreshed = false
    private var progressTicks = 0
    private var closed = false

    var volume: Float
        get() = player.volume
        set(value) { player.volume = value.coerceIn(0f, 1f) }

    init { volume = input.initialVolume }

    fun report(fact: PlayerFact) = onMainThread { if (!closed) observe(fact) }

    fun select(kind: PlaybackTrackKind, id: Int?, restore: Long? = null) = subtitles.select(kind, id, restore)

    override fun start() {
        val url = NSURL.URLWithString(input.uri)
        if (url == null) report(PlayerFact.Failed)
        if (closed) return
        picture.open(signal, skips = !input.live, embeddedCaptions::follow)
        val item = url?.let { AVPlayerItem(uRL = it) }
        item?.let { embeddedCaptions.attach(it) }
        player.replaceCurrentItemWithPlayerItem(item)
        tokens = listOf(
            center.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, `object` = item, queue = null) { _ -> report(PlayerFact.Status("Ended")) },
            center.addObserverForName(AVPlayerItemFailedToPlayToEndTimeNotification, `object` = item, queue = null) { _ -> report(PlayerFact.Failed) },
        )
        timeObserver = player.addPeriodicTimeObserverForInterval(CMTimeMakeWithSeconds(0.05, 600), queue = null) { time -> item?.let { tick(it, time) } }
        if (item != null) changes = listOf(item to "status", player to "timeControlStatus", video to "readyForDisplay")
            .map { (target, key) -> KeyValueObservation(target, key) { onMainThread { if (!presented && ready(item)) show(item) } } }
        report(PlayerFact.Tracks(PlaybackTracks()))
        scope.launch { merge(input.providerSubtitles, input.automaticSubtitles).collect { subtitles.sourcesChanged() } }
        scope.launch { input.subtitleSync.requests.collect { renderSubtitles(CMTimeGetSeconds(player.currentTime())) } }
        input.monitorTimingRequests(scope)
    }

    override fun seekTo(positionMillis: Long, settled: () -> Unit) {
        appliedInitialSeek = true
        if (input.remoteSeek != null) return owned.seekTo(positionMillis, settled)
        val arrived = leave()
        owned.seekTo(positionMillis) { arrived(); settled() }
    }

    private fun leave(): () -> Unit {
        val seek = ++seeks
        seeking = true
        presented = false
        return {
            if (seek == seeks && !closed) {
                seeking = false
                player.currentItem?.let(::show)
            }
        }
    }

    private fun ready(item: AVPlayerItem): Boolean {
        if (closed || item.status != AVPlayerItemStatusReadyToPlay) return false
        picture.sourceReady()
        if (!initialTracksRefreshed) {
            initialTracksRefreshed = true
            subtitles.refresh()
        }
        if (!input.live && !appliedInitialSeek && input.positionMillis > 0) {
            val duration = CMTimeGetSeconds(item.duration)
            if (duration.isFinite() && duration > 0) {
                appliedInitialSeek = true
                val arrived = leave()
                player.seekToTime(CMTimeMakeWithSeconds(input.positionMillis / 1000.0, 600)) { _ -> onMainThread(arrived) }
            }
        }
        return true
    }

    private fun tick(item: AVPlayerItem, time: CValue<CMTime>) {
        if (!ready(item)) return
        val seconds = CMTimeGetSeconds(time)
        if (seconds.isFinite()) renderSubtitles(seconds)
        val due = progressTicks++ % 10 == 0
        if (due) subtitles.refresh()
        if (due || !presented) show(item)
    }

    private fun show(item: AVPlayerItem) {
        if (seeking) return
        val seconds = CMTimeGetSeconds(player.currentTime())
        val duration = CMTimeGetSeconds(item.duration).takeIf { it.isFinite() && it > 0 }?.let { (it * 1000).toLong() }
        if (seconds.isFinite()) report(input.mediaProgress((seconds * 1000).toLong(), duration))
        if (owned.waiting || picture.place == PicturePlace.Player && !owned.showsVideo && !item.soundOnly) return
        presented = true
        report(PlayerFact.Presentation(PresentationProof.NativeRendererPresented, statesEnd = duration != null))
    }

    private fun renderSubtitles(seconds: Double) {
        val available = seconds.isFinite() && !captions.onExternalScreen && picture.place != PicturePlace.Window
        input.offsets.supports(audio = false, subtitles = available)
        if (!available) return
        val titleUs = (seconds * 1_000_000).toLong() + input.timelineOffsetMillis * 1000
        if (!subtitles.render(titleUs)) {
            val timing = input.subtitleSync.renderTiming(titleUs)
            embeddedCaptions.render(seconds)
            input.subtitleSync.rendered(timing, titleUs)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        picture.close(signal)
        embeddedCaptions.close()
        subtitles.close()
        captions.close()
        tokens.forEach(center::removeObserver)
        timeObserver?.let(player::removeTimeObserver)
        changes.forEach(KeyValueObservation::stop)
        player.pause()
        // Without an item the system closes its window, so this one waits for the next source to replace it.
        if (picture.place == PicturePlace.Window) return
        player.replaceCurrentItemWithPlayerItem(null)
        owned.release()
    }
}

internal val AVPlayerItem.soundOnly: Boolean get() {
    val kinds = tracks.filterIsInstance<AVPlayerItemTrack>().filter { it.enabled }.map { it.assetTrack?.mediaType }
    return kinds.isNotEmpty() && AVMediaTypeVideo !in kinds && presentationSize.useContents { width == 0.0 }
}
