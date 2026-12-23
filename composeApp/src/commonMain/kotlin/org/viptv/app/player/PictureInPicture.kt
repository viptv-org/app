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
    private val openUpNext = MutableStateFlow(false)
    val upNext: StateFlow<Boolean> = openUpNext.asStateFlow()
    fun offerNext(play: () -> Unit, upNext: Boolean = false) { offeredNext.value = play; openUpNext.value = upNext }
    fun withdrawNext(play: () -> Unit) { if (offeredNext.compareAndSet(play, null)) openUpNext.value = false }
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

internal fun pictureInPictureActions(seekable: Boolean, next: Boolean, upNext: Boolean, room: Int): List<PictureInPictureAction> {
    val transport = if (seekable) listOf(PictureInPictureAction.Back, PictureInPictureAction.Toggle, PictureInPictureAction.Forward)
        else listOf(PictureInPictureAction.Toggle)
    return when {
        !next -> transport
        transport.size < room -> transport + PictureInPictureAction.Next
        upNext && seekable -> transport - PictureInPictureAction.Forward + PictureInPictureAction.Next
        else -> transport
    }
}
