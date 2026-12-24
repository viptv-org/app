package org.viptv.app.connection

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.UIKit.UIScreen

internal fun displayShortSide(width: Int, height: Int): Int? = minOf(width, height).takeIf { it > 0 }

@OptIn(ExperimentalForeignApi::class)
internal actual fun platformDisplayShortSide(): Int? =
    UIScreen.mainScreen.nativeBounds.useContents { displayShortSide(size.width.toInt(), size.height.toInt()) }
