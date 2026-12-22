package org.viptv.app.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

// Session artwork goes through Coil so it shares the app's caches and never blocks the player.
@UnstableApi
internal class CoilBitmapLoader(private val context: Context) : BitmapLoader {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun supportsMimeType(mimeType: String): Boolean = false

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        loading { BitmapFactory.decodeByteArray(data, 0, data.size) }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        scope.launch {
            val request = ImageRequest.Builder(context).data(uri).size(ArtworkPixels).allowHardware(false).build()
            val image = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image
            val bitmap = image?.toBitmap()
            if (bitmap != null) future.set(bitmap) else future.setException(IllegalStateException("artwork unavailable"))
        }
        return future
    }

    fun close() = scope.cancel()

    private fun loading(decode: () -> Bitmap?): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        scope.launch {
            val bitmap = decode()
            if (bitmap != null) future.set(bitmap) else future.setException(IllegalStateException("artwork undecodable"))
        }
        return future
    }
}

private const val ArtworkPixels = 512