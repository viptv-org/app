package org.viptv.app.images

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.IRect

internal actual fun logoImage(bitmap: Bitmap): ImageBitmap = bitmap.asComposeImageBitmap()
internal actual fun logoBitmap(image: ImageBitmap): Bitmap = image.asSkiaBitmap()

internal actual fun trimLogoBitmap(input: Bitmap): Bitmap {
    val bounds = logoBounds(input.width, input.height) { x, y -> input.getColor(x, y) ushr 24 } ?: return input
    val result = Bitmap()
    return if (input.extractSubset(result, IRect.makeLTRB(bounds.left, bounds.top, bounds.right, bounds.bottom))) result else input
}
