package org.viptv.app.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object PictureInPictureWindow {
    private val shown = MutableStateFlow(false)
    val active: StateFlow<Boolean> = shown.asStateFlow()
    fun set(active: Boolean) { shown.value = active }

    private val offeredNext = MutableStateFlow<(() -> Unit)?>(null)
    val next: StateFlow<(() -> Unit)?> = offeredNext.asStateFlow()
    fun offerNext(play: () -> Unit) { offeredNext.value = play }
    fun withdrawNext(play: () -> Unit) { offeredNext.compareAndSet(play, null) }
}

internal enum class PictureInPictureBlocker { Television, NotPlaying, Stream, Device }

internal fun pictureInPictureBlocker(television: Boolean, playing: Boolean, streamSupports: Boolean, deviceSupports: Boolean): PictureInPictureBlocker? = when {
    television -> PictureInPictureBlocker.Television
    !playing -> PictureInPictureBlocker.NotPlaying
    !streamSupports -> PictureInPictureBlocker.Stream
    !deviceSupports -> PictureInPictureBlocker.Device
    else -> null
}

internal enum class PictureInPictureAction { Back, Toggle, Forward, Next }

internal fun pictureInPictureActions(seekable: Boolean, next: Boolean, room: Int): List<PictureInPictureAction> {
    val transport = if (seekable) listOf(PictureInPictureAction.Back, PictureInPictureAction.Toggle, PictureInPictureAction.Forward)
        else listOf(PictureInPictureAction.Toggle)
    return if (next && transport.size < room) transport + PictureInPictureAction.Next else transport
}
