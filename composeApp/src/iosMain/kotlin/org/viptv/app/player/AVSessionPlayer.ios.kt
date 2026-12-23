@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import kotlinx.cinterop.CValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.viptv.app.features.player.SessionPlayer
import platform.AVFoundation.*
import platform.AVKit.AVPlayerViewController
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSURL

internal class AVSessionPlayer private constructor(private val input: PlaybackInput, private val player: AVPlayer, private val owned: AVOwnedPlayer,
    private val external: ExternalPlayback, private val signal: ExternalPlaybackSignal, parent: CoroutineScope, private val observe: (PlayerFact) -> Unit) : SessionPlayer, OwnedPlayer by owned {
    constructor(input: PlaybackInput, player: AVPlayer, external: ExternalPlayback, signal: ExternalPlaybackSignal, parent: CoroutineScope,
        observe: (PlayerFact) -> Unit) : this(input, player, AVOwnedPlayer(player, input), external, signal, parent, observe)

    val captions = AVCaptionLayer()
    private val scope = CoroutineScope(parent.coroutineContext + Job(parent.coroutineContext[Job]))
    private val subtitles = AVProviderSubtitles(player, input, scope, captions, ::report)
    private val embeddedCaptions = AVEmbeddedCaptions(captions)
    private val center = NSNotificationCenter.defaultCenter
    private var tokens = emptyList<Any>()
    private var timeObserver: Any? = null
    private var appliedInitialSeek = false
    private var initialTracksRefreshed = false
    private var progressTicks = 0
    private var closed = false

    var volume: Float
        get() = player.volume
        set(value) { player.volume = value.coerceIn(0f, 1f) }

    init { volume = input.initialVolume }

    fun report(fact: PlayerFact) = onMainThread { if (!closed) observe(fact) }

    fun showIn(video: AVPlayerViewController) { owned.video = video }

    fun leave(video: AVPlayerViewController) { if (owned.video === video) owned.video = null }

    fun select(kind: PlaybackTrackKind, id: Int?) = subtitles.select(kind, id)

    override fun start() {
        val url = NSURL.URLWithString(input.uri)
        if (url == null) report(PlayerFact.Failed)
        if (closed) return
        external.open(signal, embeddedCaptions::follow)
        val item = url?.let { AVPlayerItem(uRL = it) }
        item?.let { embeddedCaptions.attach(it) }
        player.replaceCurrentItemWithPlayerItem(item)
        tokens = listOf(
            center.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, `object` = item, queue = null) { _ -> report(PlayerFact.Status("Ended")) },
            center.addObserverForName(AVPlayerItemFailedToPlayToEndTimeNotification, `object` = item, queue = null) { _ -> report(PlayerFact.Failed) },
        )
        timeObserver = player.addPeriodicTimeObserverForInterval(CMTimeMakeWithSeconds(0.05, 600), queue = null) { time -> item?.let { tick(it, time) } }
        report(PlayerFact.Tracks(PlaybackTracks()))
        scope.launch { input.providerSubtitles.collect { subtitles.sourcesChanged() } }
    }

    private fun tick(item: AVPlayerItem, time: CValue<CMTime>) {
        if (closed || item.status != AVPlayerItemStatusReadyToPlay) return
        external.sourceReady()
        if (!initialTracksRefreshed) {
            initialTracksRefreshed = true
            subtitles.refresh()
        }
        if (!input.live && !appliedInitialSeek && input.positionMillis > 0) {
            val duration = CMTimeGetSeconds(item.duration)
            if (duration.isFinite() && duration > 0) {
                appliedInitialSeek = true
                player.seekToTime(CMTimeMakeWithSeconds(input.positionMillis / 1000.0, 600))
            }
        }
        val seconds = CMTimeGetSeconds(time)
        if (seconds.isFinite()) {
            subtitles.render(((seconds * 1000).toLong() + input.timelineOffsetMillis) * 1000)
            if (progressTicks++ % 10 != 0) return
            subtitles.refresh()
            val duration = CMTimeGetSeconds(item.duration).takeIf { it.isFinite() && it > 0 }?.let { (it * 1000).toLong() }
            report(input.mediaProgress((seconds * 1000).toLong(), duration))
        }
        report(PlayerFact.Presentation(PresentationProof.NativeRendererPresented))
    }

    override fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        external.close(signal)
        embeddedCaptions.close()
        subtitles.close()
        captions.close()
        tokens.forEach(center::removeObserver)
        timeObserver?.let(player::removeTimeObserver)
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        owned.video = null
    }
}
