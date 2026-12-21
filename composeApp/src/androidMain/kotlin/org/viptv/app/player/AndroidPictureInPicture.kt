package org.viptv.app.player

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Log
import android.util.Rational
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.pausePlayback

@UnstableApi
object AndroidPictureInPicture {
    private const val TOGGLE = "org.viptv.app.pictureinpicture.TOGGLE"
    private const val BACK = "org.viptv.app.pictureinpicture.BACK"
    private const val FORWARD = "org.viptv.app.pictureinpicture.FORWARD"
    private const val NEXT = "org.viptv.app.pictureinpicture.NEXT"
    private const val DEFAULT_ACTION_ROOM = 3
    private const val SKIP_MILLIS = 10_000L

    private class Attached(val activity: Activity, val controller: ApplicationController, val television: Boolean, val deviceSupports: Boolean) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var session: AndroidPlaybackSession? = null
        var listening = false
    }

    private var attached: Attached? = null
    private var pipFailureLogged = false

    private val listener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) = refresh()
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = refresh()
        override fun onPlaybackStateChanged(playbackState: Int) = refresh()
        override fun onTracksChanged(tracks: Tracks) = refresh()
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                TOGGLE -> attached?.controller?.pausePlayback()
                BACK -> skip(-SKIP_MILLIS)
                FORWARD -> skip(SKIP_MILLIS)
                NEXT -> PictureInPictureWindow.next.value?.invoke()
            }
        }
    }

    fun attach(activity: Activity, controller: ApplicationController, television: Boolean) {
        detach()
        val value = Attached(activity, controller, television, activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
        val filter = IntentFilter(TOGGLE).apply { addAction(BACK); addAction(FORWARD); addAction(NEXT) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) activity.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else activity.registerReceiver(receiver, filter)
        value.listening = true
        attached = value
        PictureInPictureWindow.set(activity.isInPictureInPictureMode)
        value.scope.launch { combine(PictureInPictureWindow.next, PictureInPictureWindow.upNext) { _, _ -> }.collect { refresh() } }
    }

    fun detach() {
        val value = attached ?: return
        attached = null
        value.session?.player?.removeListener(listener)
        value.session = null
        if (value.listening) value.activity.unregisterReceiver(receiver)
        value.scope.cancel()
        PictureInPictureWindow.set(false)
    }

    fun modeChanged(active: Boolean) {
        PictureInPictureWindow.set(active)
        if (active) attached?.session?.restoreFrameRate()
    }

    fun onUserLeaveHint() {
        val value = attached ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return
        if (blocker(value) != null) return
        try {
            value.activity.enterPictureInPictureMode(params(value))
        } catch (e: IllegalArgumentException) {
            logPipFailure(e)
        }
    }

    internal fun bind(session: AndroidPlaybackSession) {
        val value = attached ?: return
        if (value.session === session) return
        value.session?.player?.removeListener(listener)
        value.session = session
        session.player.addListener(listener)
        refresh()
    }

    internal fun unbind(session: AndroidPlaybackSession) {
        val value = attached ?: return
        if (value.session !== session) return
        session.player.removeListener(listener)
        value.session = null
        refresh()
    }

    private fun refresh() {
        val value = attached ?: return
        if (value.television) return
        try {
            value.activity.setPictureInPictureParams(params(value))
        } catch (e: IllegalArgumentException) {
            logPipFailure(e)
        }
    }

    private fun logPipFailure(throwable: IllegalArgumentException) {
        if (pipFailureLogged) return
        pipFailureLogged = true
        Log.w("VIPTV_PIP", "Picture-in-Picture rejected the params", throwable)
    }

    private fun params(value: Attached): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        aspectRatio(value)?.let(builder::setAspectRatio)
        builder.setActions(actions(value))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAutoEnterEnabled(blocker(value) == null)
        return builder.build()
    }

    private fun blocker(value: Attached): PictureInPictureBlocker? = pictureInPictureBlocker(television = value.television,
        playing = playing(value), streamSupports = streamSupports(value), deviceSupports = value.deviceSupports)

    private fun playing(value: Attached): Boolean {
        val player = value.session?.player ?: return false
        return player.playWhenReady && player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED
    }

    private fun streamSupports(value: Attached): Boolean {
        val player = value.session?.player ?: return false
        if (player.videoSize.width <= 0 || player.videoSize.height <= 0) return false
        return player.currentTracks.groups.none { group ->
            group.type == C.TRACK_TYPE_VIDEO && (0 until group.length).any { group.getTrackFormat(it).drmInitData != null }
        }
    }

    private fun aspectRatio(value: Attached): Rational? {
        val size = value.session?.player?.videoSize ?: return null
        return clampPipAspectRatio(size.width, size.height)
    }

    internal fun windowActions(activity: Activity, seekable: Boolean): List<PictureInPictureAction> = pictureInPictureActions(seekable,
        next = PictureInPictureWindow.next.value != null, upNext = PictureInPictureWindow.upNext.value,
        room = runCatching { activity.maxNumPictureInPictureActions }.getOrDefault(DEFAULT_ACTION_ROOM))

    private fun actions(value: Attached): List<RemoteAction> {
        val context = value.activity
        val playing = value.session?.player?.playWhenReady == true
        return windowActions(context, value.session?.seekable == true).map {
            when (it) {
                PictureInPictureAction.Back -> action(context, BACK, 2, android.R.drawable.ic_media_rew, "Back 10 seconds")
                PictureInPictureAction.Toggle -> if (playing) action(context, TOGGLE, 1, android.R.drawable.ic_media_pause, "Pause")
                    else action(context, TOGGLE, 1, android.R.drawable.ic_media_play, "Play")
                PictureInPictureAction.Forward -> action(context, FORWARD, 3, android.R.drawable.ic_media_ff, "Forward 10 seconds")
                PictureInPictureAction.Next -> action(context, NEXT, 4, android.R.drawable.ic_media_next, "Next episode")
            }
        }
    }

    private fun action(context: Context, action: String, code: Int, icon: Int, label: String) = RemoteAction(
        Icon.createWithResource(context, icon), label, label, PendingIntent.getBroadcast(context, code,
            Intent(action).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))

    private fun skip(deltaMillis: Long) {
        val value = attached ?: return
        val session = value.session ?: return
        value.scope.launch { session.skip(deltaMillis) }
    }
}

private val MIN_PIP_ASPECT_RATIO = Rational(100, 239)
private val MAX_PIP_ASPECT_RATIO = Rational(239, 100)
private val DEFAULT_PIP_ASPECT_RATIO = Rational(16, 9)

internal fun clampPipAspectRatio(width: Int, height: Int): Rational {
    if (width <= 0 || height <= 0) return DEFAULT_PIP_ASPECT_RATIO
    val ratio = Rational(width, height)
    return when {
        ratio < MIN_PIP_ASPECT_RATIO -> MIN_PIP_ASPECT_RATIO
        ratio > MAX_PIP_ASPECT_RATIO -> MAX_PIP_ASPECT_RATIO
        else -> ratio
    }
}
