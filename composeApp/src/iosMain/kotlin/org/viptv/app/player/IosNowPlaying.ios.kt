@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import coil3.toBitmap
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlin.math.roundToLong
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image as SkiaImage
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.kCFAllocatorDefault
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSDate
import platform.Foundation.NSNumber
import platform.Foundation.NSData
import platform.Foundation.timeIntervalSince1970
import platform.MediaPlayer.MPChangePlaybackPositionCommandEvent
import platform.MediaPlayer.MPMediaItemArtwork
import platform.MediaPlayer.MPMediaItemPropertyAlbumTitle
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoMediaTypeVideo
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyIsLiveStream
import platform.MediaPlayer.MPNowPlayingInfoPropertyMediaType
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPNowPlayingPlaybackStatePaused
import platform.MediaPlayer.MPNowPlayingPlaybackStatePlaying
import platform.MediaPlayer.MPNowPlayingPlaybackStateStopped
import platform.MediaPlayer.MPRemoteCommand
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandEvent
import platform.MediaPlayer.MPRemoteCommandHandlerStatus
import platform.MediaPlayer.MPRemoteCommandHandlerStatusCommandFailed
import platform.MediaPlayer.MPRemoteCommandHandlerStatusNoActionableNowPlayingItem
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.MediaPlayer.MPSeekCommandEvent
import platform.MediaPlayer.MPSeekCommandEventType
import platform.UIKit.UIImage

internal class IosMediaCallbacks(
    val play: () -> Unit,
    val pause: () -> Unit,
    val seekTo: (Long) -> Unit,
    val next: () -> Unit,
    val previous: () -> Unit,
)

internal class IosNowPlayingSession {
    private val infoCenter = MPNowPlayingInfoCenter.defaultCenter()
    private val commandCenter = MPRemoteCommandCenter.sharedCommandCenter()
    private val targets = mutableMapOf<MediaRemoteCommand, Any>()
    private val tracker = NowPlayingUpdateTracker()
    private var callbacks: IosMediaCallbacks? = null
    private var state: MediaSessionState? = null
    private var artworkUrl: String? = null
    private var artworkItem: MPMediaItemArtwork? = null
    private var released = false
    private var commandsRegistered = false

    fun start(callbacks: IosMediaCallbacks) {
        if (released) return
        this.callbacks = callbacks
        if (!commandsRegistered) {
            commandsRegistered = true
            commandCenter.skipForwardCommand.preferredIntervals = listOf(NSNumber(double = MediaSeekStepMillis / 1000.0))
            commandCenter.skipBackwardCommand.preferredIntervals = listOf(NSNumber(double = MediaSeekStepMillis / 1000.0))
            for (command in MediaRemoteCommand.entries) {
                val remote = remoteCommand(command) ?: continue
                remote.enabled = false
                targets[command] = remote.addTargetWithHandler { event -> dispatch(command, event) }
            }
        }
        applyCommands(state)
        state?.let(::publish)
    }

    fun update(state: MediaSessionState?) {
        if (released) return
        this.state = state
        applyCommands(state)
        when (tracker.next(state, nowMillis())) {
            NowPlayingUpdate.None -> Unit
            NowPlayingUpdate.Clear -> clearNowPlaying()
            NowPlayingUpdate.Publish -> state?.let(::publish)
        }
    }

    fun setArtwork(artwork: MediaSessionArtwork?, image: UIImage?) {
        if (released) return
        val current = state?.metadata?.preferredArtwork()
        if (current?.url != artwork?.url) return
        artworkUrl = artwork?.url
        artworkItem = image?.let { MPMediaItemArtwork(it) }
        state?.let(::publish)
    }

    fun release() {
        if (released) return
        released = true
        callbacks = null
        state = null
        for ((command, target) in targets) {
            remoteCommand(command)?.apply {
                removeTarget(target)
                enabled = false
            }
        }
        targets.clear()
        infoCenter.nowPlayingInfo = null
        infoCenter.playbackState = MPNowPlayingPlaybackStateStopped
        artworkUrl = null
        artworkItem = null
    }

    private fun remoteCommand(command: MediaRemoteCommand): MPRemoteCommand? = when (command) {
        MediaRemoteCommand.Play -> commandCenter.playCommand
        MediaRemoteCommand.Pause -> commandCenter.pauseCommand
        MediaRemoteCommand.TogglePlayPause -> commandCenter.togglePlayPauseCommand
        MediaRemoteCommand.NextTrack -> commandCenter.nextTrackCommand
        MediaRemoteCommand.PreviousTrack -> commandCenter.previousTrackCommand
        MediaRemoteCommand.ChangePosition -> commandCenter.changePlaybackPositionCommand
        MediaRemoteCommand.SeekForward -> commandCenter.skipForwardCommand
        MediaRemoteCommand.SeekBackward -> commandCenter.skipBackwardCommand
    }

    private fun applyCommands(state: MediaSessionState?) {
        val enabled = enabledMediaCommands(state?.actions.orEmpty())
        for (command in targets.keys) {
            remoteCommand(command)?.enabled = command in enabled
        }
    }

    private fun dispatch(command: MediaRemoteCommand, event: MPRemoteCommandEvent?): MPRemoteCommandHandlerStatus {
        if (released) return MPRemoteCommandHandlerStatusNoActionableNowPlayingItem
        val current = state ?: return MPRemoteCommandHandlerStatusCommandFailed
        val callback = callbacks ?: return MPRemoteCommandHandlerStatusNoActionableNowPlayingItem
        val eventPosition = (event as? MPChangePlaybackPositionCommandEvent)?.positionTime
            ?.takeIf { it.isFinite() }
            ?.let { (it * 1000.0).roundToLong() }
        val seekEvent = event as? MPSeekCommandEvent
        val seekPhase = when {
            seekEvent != null -> if (seekEvent.type == MPSeekCommandEventType.MPSeekCommandEventTypeEndSeeking) MediaSeekPhase.End else MediaSeekPhase.Begin
            command == MediaRemoteCommand.SeekForward || command == MediaRemoteCommand.SeekBackward -> MediaSeekPhase.Begin
            else -> null
        }
        val intent = mediaCommandIntent(
            command = command,
            playing = current.playing,
            positionMillis = current.position?.positionMillis ?: 0L,
            durationMillis = current.position?.durationMillis,
            eventPositionMillis = eventPosition,
            actions = current.actions,
            seekPhase = seekPhase,
        ) ?: return MPRemoteCommandHandlerStatusCommandFailed
        when (intent) {
            MediaRemoteIntent.Ignore -> Unit
            MediaRemoteIntent.Play -> callback.play()
            MediaRemoteIntent.Pause -> callback.pause()
            is MediaRemoteIntent.SeekTo -> callback.seekTo(intent.positionMillis)
            MediaRemoteIntent.Next -> callback.next()
            MediaRemoteIntent.Previous -> callback.previous()
        }
        return MPRemoteCommandHandlerStatusSuccess
    }

    private fun publish(state: MediaSessionState) {
        val info = mediaNowPlayingInfo(state) ?: run {
            clearNowPlaying()
            return
        }
        val entries = mutableMapOf<Any?, Any>()
        entries[MPMediaItemPropertyTitle] = info.title
        info.artist?.takeIf { it.isNotBlank() }?.let { entries[MPMediaItemPropertyArtist] = it }
        info.album?.takeIf { it.isNotBlank() }?.let { entries[MPMediaItemPropertyAlbumTitle] = it }
        info.durationSeconds?.let { entries[MPMediaItemPropertyPlaybackDuration] = NSNumber(double = it) }
        entries[MPNowPlayingInfoPropertyElapsedPlaybackTime] = NSNumber(double = info.elapsedSeconds)
        entries[MPNowPlayingInfoPropertyPlaybackRate] = NSNumber(double = info.playbackRate)
        entries[MPNowPlayingInfoPropertyIsLiveStream] = NSNumber(bool = info.live)
        entries[MPNowPlayingInfoPropertyMediaType] = NSNumber(long = MPNowPlayingInfoMediaTypeVideo.toLong())
        if (info.artwork != null && info.artwork.url == artworkUrl) artworkItem?.let { entries[MPMediaItemPropertyArtwork] = it }
        infoCenter.nowPlayingInfo = entries
        infoCenter.playbackState = if (state.playing) MPNowPlayingPlaybackStatePlaying else MPNowPlayingPlaybackStatePaused
    }

    private fun clearNowPlaying() {
        infoCenter.nowPlayingInfo = null
        infoCenter.playbackState = MPNowPlayingPlaybackStateStopped
    }

    private fun nowMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
}

internal suspend fun loadIosNowPlayingArtwork(context: coil3.PlatformContext, url: String): UIImage? {
    val request = coil3.request.ImageRequest.Builder(context)
        .data(url)
        .size(512)
        .build()
    val image = (coil3.SingletonImageLoader.get(context).execute(request) as? coil3.request.SuccessResult)?.image ?: return null
    val bitmap = image.toBitmap()
    val skia = SkiaImage.makeFromBitmap(bitmap)
    val png = try { skia.encodeToData(EncodedImageFormat.PNG)?.bytes } finally { skia.close() } ?: return null
    if (png.isEmpty()) return null
    val data = png.usePinned { pinned ->
        val cfData = CFDataCreate(kCFAllocatorDefault, pinned.addressOf(0).reinterpret(), png.size.toLong())
        CFBridgingRelease(cfData?.reinterpret()) as? NSData
    } ?: return null
    return UIImage(data = data)
}
