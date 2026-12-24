package org.viptv.app.connection

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.UIKit.UIScreen

@OptIn(ExperimentalForeignApi::class)
internal actual fun platformDisplayShortSide(): Int? =
    UIScreen.mainScreen.nativeBounds.useContents { minOf(size.width, size.height).toInt().takeIf { it > 0 } }
