package org.viptv.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class Media3RedirectTest {
    private val stream = ByteArray(188 * 64) { (it % 188).toByte() }
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val certificate = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
    private lateinit var plain: HttpServer
    private lateinit var secure: HttpsServer
    private lateinit var defaultSockets: SSLSocketFactory

    @Before fun start() {
        secure = HttpsServer.create(InetSocketAddress(loopback, 0), 0).apply {
            httpsConfigurator = HttpsConfigurator(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslContext())
            createContext("/live.ts") { it.send(200, stream) }
            start()
        }
        plain = HttpServer.create(InetSocketAddress(loopback, 0), 0).apply {
            createContext("/live.ts") { it.send(200, stream) }
            createContext("/to-https") { it.redirect("https://127.0.0.1:${secure.address.port}/live.ts") }
            createContext("/to-host") { it.redirect("http://localhost:${address.port}/live.ts") }
            start()
        }
        defaultSockets = HttpsURLConnection.getDefaultSSLSocketFactory()
        HttpsURLConnection.setDefaultSSLSocketFactory(HandshakeCertificates.Builder()
            .addTrustedCertificate(certificate.certificate).build().sslSocketFactory())
    }

    @After fun stop() {
        HttpsURLConnection.setDefaultSSLSocketFactory(defaultSockets)
        plain.stop(0); secure.stop(0)
    }

    @Test fun anHttpStreamRedirectedToHttpsPlays() {
        assertContentEquals(stream, media3DataSourceFactory(RuntimeEnvironment.getApplication()).read(redirect("to-https")))
    }

    @Test fun anHttpStreamRedirectedToAnotherHostPlays() {
        assertContentEquals(stream, media3DataSourceFactory(RuntimeEnvironment.getApplication()).read(redirect("to-host")))
    }

    @Test fun theHttpFactoryFollowsCrossProtocolRedirectsWithHeadersAndTimeout() {
        val source = media3HttpDataSourceFactory(mapOf("User-Agent" to "VIPTV-test"), readTimeoutMs = 60_000)
        assertContentEquals(stream, source.read(redirect("to-https")))
    }

    @Test fun everyMedia3HttpSourceIsBuiltByTheSharedFactory() {
        val roots = listOf(File("src/androidMain"), File("../androidApp/src/main"))
        roots.forEach { assertTrue(it.isDirectory, "Missing source root ${it.absolutePath}") }
        val sources = roots.flatMap { root -> root.walkTopDown().filter { it.extension == "kt" }.toList() }
        val builders = Regex("""\b(DefaultHttpDataSource|DefaultDataSource|OkHttpDataSource|CronetDataSource)\.Factory\(""")
        val offenders = sources.filter { it.name != "Media3DataSources.kt" && builders.containsMatchIn(it.readText()) } +
            sources.filter { val text = it.readText(); "ExoPlayer.Builder(" in text && ".setMediaSourceFactory(" !in text }
        assertEquals(emptyList(), offenders.map { it.path }, "Build Media3 data sources with media3DataSourceFactory so they follow cross-protocol redirects")
    }

    private fun redirect(path: String) = "http://127.0.0.1:${plain.address.port}/$path"

    private fun DataSource.Factory.read(url: String): ByteArray {
        val source = createDataSource()
        try {
            source.open(DataSpec(Uri.parse(url)))
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val read = source.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT) break
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        } finally { source.close() }
    }

    private fun HttpExchange.send(status: Int, body: ByteArray) {
        responseHeaders.add("Content-Type", "video/mp2t")
        sendResponseHeaders(status, body.size.toLong())
        responseBody.use { it.write(body) }
    }

    private fun HttpExchange.redirect(location: String) {
        responseHeaders.add("Location", location)
        sendResponseHeaders(302, -1)
        close()
    }
}
