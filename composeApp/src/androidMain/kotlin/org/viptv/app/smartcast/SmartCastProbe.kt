package org.viptv.app.smartcast

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

// Discovery asks every candidate for the unauthenticated deviceinfo document. One client keeps that
// walk from building a TLS context and connection pool per address, and the pin is only claimed
// after pairing.
internal class SmartCastProbe(
    private val timeoutMillis: Long = 1_200,
    private val maxResponseBytes: Long = 65_536,
) {
    private val trust = SmartCastTrustManager(null)
    private val client = OkHttpClient.Builder()
        .sslSocketFactory(
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }.socketFactory,
            trust,
        )
        .hostnameVerifier { _, _ -> true }
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(700, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .writeTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .build()

    suspend fun deviceInfo(origin: String): String? = withContext(Dispatchers.IO) {
        val canonical = try {
            SmartCastTransport.canonicalOrigin(origin)
        } catch (_: Exception) {
            return@withContext null
        }
        val request = Request.Builder().url("$canonical/state/device/deviceinfo").get().build()
        try {
            client.newCall(request).execute().use { response ->
                if (response.code != 200) return@withContext null
                response.body.byteStream().use(::readBounded)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun readBounded(stream: InputStream): String? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            if (output.size().toLong() + count > maxResponseBytes) return null
            output.write(buffer, 0, count)
        }
        return output.toString(Charsets.UTF_8.name())
    }
}
