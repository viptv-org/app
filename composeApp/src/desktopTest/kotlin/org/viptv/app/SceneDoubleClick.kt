package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType

const val DOUBLE_CLICK_MILLIS = 42L

private const val DoubleTapMinTimeMillis = 40L

// Compose times the double tap on the wall clock: send both taps before rendering any frame.
@OptIn(ExperimentalComposeUiApi::class)
fun ImageComposeScene.doubleClick(at: Offset, timeMillis: Long) {
    val firstUp = timeMillis + 1
    val secondDown = firstUp + DoubleTapMinTimeMillis
    sendPointerEvent(PointerEventType.Press, at, type = PointerType.Mouse, timeMillis = timeMillis)
    sendPointerEvent(PointerEventType.Release, at, type = PointerType.Mouse, timeMillis = firstUp)
    sendPointerEvent(PointerEventType.Press, at, type = PointerType.Mouse, timeMillis = secondDown)
    sendPointerEvent(PointerEventType.Release, at, type = PointerType.Mouse, timeMillis = secondDown + 1)
}
