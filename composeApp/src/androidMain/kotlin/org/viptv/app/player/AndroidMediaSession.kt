package org.viptv.app.player

import android.app.PendingIntent
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaSession

internal class AndroidMediaSession(context: Context, player: Player,
    titleClock: (positionMillis: Long, durationMillis: Long?) -> PlayerFact.Progress,
    seek: (Long) -> Unit, skip: (Long) -> Unit) {
    private val bitmapLoader = CoilBitmapLoader(context.applicationContext)
    private var appliedMetadata: MediaMetadata? = null
    private val seekPlayer = object : ForwardingPlayer(player) {
        private fun title(mediaMillis: Long) = titleClock(mediaMillis, null).positionMillis
        private fun titleDuration(mediaMillis: Long) =
            titleClock(0, mediaMillis.takeIf { it != C.TIME_UNSET && it > 0 }).durationMillis ?: C.TIME_UNSET
        override fun getCurrentPosition() = title(super.getCurrentPosition())
        override fun getContentPosition() = title(super.getContentPosition())
        override fun getBufferedPosition() = title(super.getBufferedPosition())
        override fun getContentBufferedPosition() = title(super.getContentBufferedPosition())
        override fun getDuration() = titleDuration(super.getDuration())
        override fun getContentDuration() = titleDuration(super.getContentDuration())
        override fun seekTo(positionMs: Long) { seek(positionMs) }
        override fun seekTo(mediaItemIndex: Int, positionMs: Long) { seek(positionMs) }
        override fun seekBack() { skip(-player.seekBackIncrement) }
        override fun seekForward() { skip(player.seekForwardIncrement) }
    }
    val session: MediaSession = MediaSession.Builder(context, seekPlayer)
        .setId(java.util.UUID.randomUUID().toString())
        .setBitmapLoader(bitmapLoader)
        .setCallback(WithoutNext)
        .apply { launchIntent(context)?.let(::setSessionActivity) }
        .build()

    fun metadata(value: MediaMetadata) {
        if (value == appliedMetadata) return
        val player = session.player
        if (player.currentMediaItem == null) return
        appliedMetadata = value
        for (index in player.currentMediaItemIndex until player.mediaItemCount)
            player.replaceMediaItem(index, player.getMediaItemAt(index).buildUpon().setMediaMetadata(value).build())
    }

    fun close() { session.release(); bitmapLoader.close() }
}

// The next item is the same channel's next connection, which is nothing to skip to.
private object WithoutNext : MediaSession.Callback {
    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
        val accepted = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
        return accepted.setAvailablePlayerCommands(accepted.build().availablePlayerCommands.buildUpon()
            .removeAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM).build()).build()
    }
}

private fun launchIntent(context: Context): PendingIntent? =
    context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
        PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
