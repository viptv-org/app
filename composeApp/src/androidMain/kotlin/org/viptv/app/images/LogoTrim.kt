package org.viptv.app.images

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap

internal actual fun logoImage(bitmap: Bitmap): ImageBitmap = bitmap.asImageBitmap()
internal actual fun logoBitmap(image: ImageBitmap): Bitmap = image.asAndroidBitmap()

internal actual fun trimLogoBitmap(input: Bitmap): Bitmap {
    val readable = if (input.config == Bitmap.Config.HARDWARE) input.copy(Bitmap.Config.ARGB_8888, false) ?: return input else input
    if (readable.width.toLong() * readable.height > 2_000_000) return readable
    val pixels = IntArray(readable.width * readable.height)
    readable.getPixels(pixels, 0, readable.width, 0, 0, readable.width, readable.height)
    val bounds = logoBounds(readable.width, readable.height) { x, y -> pixels[y * readable.width + x] ushr 24 } ?: return readable
    return Bitmap.createBitmap(readable, bounds.left, bounds.top, bounds.right - bounds.left, bounds.bottom - bounds.top)
}
