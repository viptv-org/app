package org.viptv.app.components

import androidx.compose.ui.input.pointer.PointerIcon
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage

private val blankPointerIcon: PointerIcon? by lazy {
    runCatching {
        if (GraphicsEnvironment.isHeadless()) return@runCatching null
        val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
        PointerIcon(Toolkit.getDefaultToolkit().createCustomCursor(image, Point(0, 0), "hidden"))
    }.getOrNull()
}

internal actual fun hiddenPointerIcon(): PointerIcon? = blankPointerIcon
