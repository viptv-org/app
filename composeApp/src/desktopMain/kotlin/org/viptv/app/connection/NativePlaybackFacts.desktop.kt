package org.viptv.app.connection

import java.awt.Toolkit

internal actual fun nativePlaybackPlatform(): String = "desktop"
internal actual fun nativeDisplayBounds(): Pair<Int, Int> = runCatching {
    Toolkit.getDefaultToolkit().screenSize.let { it.width to it.height }
}.getOrDefault(1920 to 1080).let { (width, height) ->
    width.coerceIn(2, 16384) to height.coerceIn(2, 16384)
}
