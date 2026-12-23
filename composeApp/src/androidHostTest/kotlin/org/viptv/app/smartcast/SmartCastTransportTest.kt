package org.viptv.app.smartcast

import java.io.IOException
import java.security.SecureRandom
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.viptv.app.features.settings.VizioTv
import org.viptv.engine.wire.VizioControllerOutput
import org.viptv.engine.wire.VizioControllerOutputKind
import org.viptv.engine.wire.VizioFailure
import org.viptv.engine.wire.VizioFailureKind
import org.viptv.engine.wire.VizioHttpMethod
import org.viptv.engine.wire.VizioRequest

class SmartCastTransportTest {
    private val origin = "https://192.0.2.10:7345"

    private fun request(
        url: String,
        method: VizioHttpMethod = VizioHttpMethod.GET,
        timeoutMillis: Long = 2_000,
        maxResponseBytes: Long = 65_536,
    ) = VizioRequest(method, url, emptyMap(), null, timeoutMillis, maxResponseBytes)

    @Test fun rejectsARequestOutsideTheSelectedOriginBeforeNetworking() = runBlocking {
        val transport = SmartCastTransport(origin)
        assertTrue(expectError { transport.execute(request("https://192.0.2.11:7345/state/device/deviceinfo")) } is IllegalArgumentException)
    }

    @Test fun rejectsCleartextAndHostileUrls() = runBlocking {
        val transport = SmartCastTransport(origin)
        assertTrue(expectError { transport.execute(request("http://192.0.2.10:7345/ping")) } is IllegalArgumentException)
        assertTrue(expectError { transport.execute(request("https://192.0.2.10:7345/ping?x=1")) } is IllegalArgumentException)
        assertTrue(expectError { transport.execute(request("https://user@192.0.2.10:7345/ping")) } is IllegalArgumentException)
    }

    @Test fun acceptsASelfSignedTvAndCapturesItsFingerprint() = runBlocking {
        FakeVizioTv(selfSignedTv()).use { tv ->
            val transport = SmartCastTransport(tv.origin)
            val response = transport.execute(request("${tv.origin}/state/device/deviceinfo"))
            assertEquals(200, response.status)
            assertEquals(tv.fingerprint, transport.observedFingerprint)
        }
    }

    @Test fun aPinnedCertificateIsTrusted() = runBlocking {
        FakeVizioTv(selfSignedTv()).use { tv ->
            val transport = SmartCastTransport(tv.origin, tv.fingerprint)
            assertEquals(200, transport.execute(request("${tv.origin}/state/device/deviceinfo")).status)
        }
    }

    @Test fun aDifferentCertificateOnTheSameHostIsRejected() = runBlocking {
        val wrongPin = certificateFingerprint(selfSignedTv().certificate)
        FakeVizioTv(selfSignedTv()).use { tv ->
            val transport = SmartCastTransport(tv.origin, wrongPin)
            assertTrue(expectError { transport.execute(request("${tv.origin}/state/device/deviceinfo")) } is IOException)
        }
    }

    @Test fun aMovedTvIsRecognisedByItsCertificateAndNeverByItsName() = runBlocking {
        FakeVizioTv(selfSignedTv()).use { stranger ->
            FakeVizioTv(selfSignedTv()).use { paired ->
                val oldOrigin = "https://192.0.2.10:7345"
                val tokens = MemoryTokens().apply { saveToken(oldOrigin, "paired-token"); saveCertificatePin(oldOrigin, paired.fingerprint) }
                val moves = mutableListOf<VizioTv>()
                val moved = relocateSmartCastTv(
                    VizioTv("Living Room", oldOrigin), tokens,
                    connect = { tvOrigin, credentials ->
                        SmartCastClient(tvOrigin, SmartCastTransport(tvOrigin, credentials.loadCertificatePin(tvOrigin)),
                            PingDriver(tvOrigin, requireNotNull(credentials.loadToken(tvOrigin))), credentials)
                    },
                    search = { found ->
                        found(VizioTv("Living Room", stranger.origin))
                        found(VizioTv("Living Room", paired.origin))
                    },
                    moved = { moves += it; true },
                )
                assertTrue(moved)
                assertEquals(listOf(paired.origin), moves.map { it.origin })
                assertEquals("paired-token", paired.requestHeaders["AUTH"])
                assertNull("The token never reaches another device", stranger.requestLine)
                assertEquals(mapOf(paired.origin to "paired-token"), tokens.tokens)
                assertEquals(mapOf(paired.origin to paired.fingerprint), tokens.pins)
            }
        }
    }

    private fun deviceName(body: String): String? =
        runCatching {
            Json.parseToJsonElement(body).jsonObject["ITEMS"]!!.let { it as kotlinx.serialization.json.JsonArray }
                .first().jsonObject["VALUE"]!!.jsonObject["CAST_NAME"]!!.let { it as kotlinx.serialization.json.JsonPrimitive }.content
        }.getOrNull()

    private fun pinnedConnect(origin: String, credentials: SmartCastCredentialStore): SmartCastClient =
        SmartCastClient(origin, SmartCastTransport(origin, credentials.loadCertificatePin(origin)),
            RefreshDriver(origin, requireNotNull(credentials.loadToken(origin))), credentials)

    @Test fun refreshingThePairedTvReadsItsNewNameAndModelOverThePinnedConnection() = runBlocking {
        FakeVizioTv(selfSignedTv()).use { paired ->
            val tokens = MemoryTokens().apply {
                saveToken(paired.origin, "paired-token")
                saveCertificatePin(paired.origin, paired.fingerprint)
            }
            paired.body = """{"STATUS":{"RESULT":"SUCCESS","DETAIL":"Success"},"ITEMS":[{"NAME":"VIZIO Device Info","CNAME":"deviceinfo","TYPE":"T_VIZIO_DEVICE_INFO_V1","VALUE":{"MODEL_NAME":"V4K65X-0804","CAST_NAME":"Living Room 65"}}]}"""
            val refreshed = refreshSmartCastTv(
                VizioTv("Living Room", paired.origin, "V4K55X-0804"), tokens,
                connect = ::pinnedConnect,
                deviceName = ::deviceName,
            )
            assertEquals(VizioTv("Living Room 65", paired.origin, "V4K65X-0804"), refreshed)
            assertEquals(listOf("GET /state/device/power_mode HTTP/1.1", "GET /state/device/deviceinfo HTTP/1.1"), paired.seenLines.toList())
            assertEquals(listOf("paired-token"), paired.seenHeaders.mapNotNull { it["AUTH"] })
        }
    }

    @Test fun anotherVizioThatTookTheAddressIsOfflineAndNeverAskedForItsIdentity() = runBlocking {
        val pairedCertificate = selfSignedTv()
        FakeVizioTv(selfSignedTv()).use { stranger ->
            val tokens = MemoryTokens().apply {
                saveToken(stranger.origin, "paired-token")
                saveCertificatePin(stranger.origin, certificateFingerprint(pairedCertificate.certificate))
            }
            stranger.body = """{"STATUS":{"RESULT":"SUCCESS","DETAIL":"Success"},"ITEMS":[{"NAME":"VIZIO Device Info","CNAME":"deviceinfo","TYPE":"T_VIZIO_DEVICE_INFO_V1","VALUE":{"MODEL_NAME":"V4K65X-0804","CAST_NAME":"Guest Room"}}]}"""
            val refreshed = refreshSmartCastTv(
                VizioTv("Living Room", stranger.origin, "V4K55X-0804"), tokens,
                connect = ::pinnedConnect,
                deviceName = ::deviceName,
            )
            assertNull(refreshed)
            assertTrue("Another TV must never receive a request: ${stranger.seenLines}", stranger.seenLines.isEmpty())
        }
    }

    @Test fun withoutAStoredPinTheTvIsNeverAskedAnything() = runBlocking {
        FakeVizioTv(selfSignedTv()).use { tv ->
            val tokens = MemoryTokens().apply { saveToken(tv.origin, "paired-token") }
            val refreshed = refreshSmartCastTv(VizioTv("Living Room", tv.origin), tokens, connect = ::pinnedConnect, deviceName = ::deviceName)
            assertNull(refreshed)
            assertTrue("Without a pin the address is offline: ${tv.seenLines}", tv.seenLines.isEmpty())
        }
    }

    private class RefreshDriver(private val origin: String, private val token: String) : SmartCastDriver {
        private var nextId = 0u
        private var path = ""
        override fun start(operation: String, input: String): VizioControllerOutput {
            nextId++
            path = when (operation) {
                "pingAuth" -> "/state/device/power_mode"
                "deviceInfo" -> "/state/device/deviceinfo"
                else -> error("Unexpected operation $operation")
            }
            val headers = if (operation == "pingAuth") mapOf("AUTH" to token) else emptyMap()
            return VizioControllerOutput(VizioControllerOutputKind.REQUEST, nextId.toLong(),
                VizioRequest(VizioHttpMethod.GET, origin + path, headers, null, 2_000, 65_536), null, null, false)
        }
        override fun resolve(requestId: UInt, status: Int, body: String) =
            if (path.endsWith("deviceinfo")) VizioControllerOutput(VizioControllerOutputKind.COMPLETE, null, null,
                Json.parseToJsonElement(body).jsonObject, null, false)
            else VizioControllerOutput(VizioControllerOutputKind.COMPLETE, null, null, null, null, false)
        override fun reject(requestId: UInt) = VizioControllerOutput(VizioControllerOutputKind.ERROR, null, null, null,
            VizioFailure(VizioFailureKind.TRANSPORT, "unreachable", true, null), false)
        override fun cancel() = Unit
        override fun credential(): String? = null
        override fun clearCredential() = Unit
        override fun close() = Unit
    }

    private class PingDriver(private val origin: String, private val token: String) : SmartCastDriver {
        override fun start(operation: String, input: String) = VizioControllerOutput(VizioControllerOutputKind.REQUEST, 1,
            VizioRequest(VizioHttpMethod.GET, "$origin/state/device/power_mode", mapOf("AUTH" to token), null, 2_000, 65_536), null, null, false)
        override fun resolve(requestId: UInt, status: Int, body: String) =
            VizioControllerOutput(VizioControllerOutputKind.COMPLETE, null, null, null, null, false)
        override fun reject(requestId: UInt) = VizioControllerOutput(VizioControllerOutputKind.ERROR, null, null, null,
            VizioFailure(VizioFailureKind.TRANSPORT, "unreachable", true, null), false)
        override fun cancel() = Unit
        override fun credential(): String? = null
        override fun clearCredential() = Unit
        override fun close() = Unit
    }

    private class MemoryTokens : SmartCastCredentialStore {
        val tokens = java.util.concurrent.ConcurrentHashMap<String, String>()
        val pins = java.util.concurrent.ConcurrentHashMap<String, String>()
        override fun loadToken(tvOrigin: String): String? = tokens[tvOrigin]
        override fun loadCertificatePin(tvOrigin: String): String? = pins[tvOrigin]
        override fun saveToken(tvOrigin: String, token: String) { tokens[tvOrigin] = token }
        override fun saveCertificatePin(tvOrigin: String, pin: String) { pins[tvOrigin] = pin }
        override fun clear(tvOrigin: String) { tokens.remove(tvOrigin); pins.remove(tvOrigin) }
    }

    @Test fun roundTripsMethodHeadersAndBody() = runBlocking {
        FakeVizioTv(selfSignedTv()).use { tv ->
            tv.status = 200
            tv.body = """{"ok":true}"""
            val transport = SmartCastTransport(tv.origin, tv.fingerprint)
            val response = transport.execute(VizioRequest(
                VizioHttpMethod.PUT,
                "${tv.origin}/key_command/",
                mapOf("AUTH" to "secret"),
                buildJsonObject { put("KEYLIST", "x") },
                2_000,
                65_536,
            ))
            assertEquals(200, response.status)
            assertEquals("""{"ok":true}""", response.body)
            assertEquals("PUT /key_command/ HTTP/1.1", tv.requestLine)
            assertEquals("secret", tv.requestHeaders["AUTH"])
            assertEquals("""{"KEYLIST":"x"}""", tv.requestBody)
        }
    }

    @Test fun rejectsRedirects() = runBlocking {
        FakeVizioTv(selfSignedTv()).use { tv ->
            tv.status = 302
            tv.headers = mapOf("Location" to "https://evil.example/")
            val transport = SmartCastTransport(tv.origin, tv.fingerprint)
            assertTrue(expectError { transport.execute(request("${tv.origin}/state/device/deviceinfo")) } is IllegalArgumentException)
        }
    }

    @Test fun enforcesTheResponseSizeLimit() = runBlocking {
        FakeVizioTv(selfSignedTv()).use { tv ->
            tv.body = "a".repeat(64)
            val transport = SmartCastTransport(tv.origin, tv.fingerprint)
            val error = expectError {
                transport.execute(VizioRequest(VizioHttpMethod.GET, "${tv.origin}/ping", emptyMap(), null, 2_000, 8))
            }
            assertTrue(error is IllegalArgumentException)
        }
    }

    private suspend fun expectError(block: suspend () -> SmartCastHttpResponse): Throwable =
        try {
            block()
            AssertionError("expected the request to fail")
        } catch (error: Throwable) {
            error
        }

    private fun selfSignedTv(): HeldCertificate = HeldCertificate.Builder()
        .addSubjectAlternativeName("localhost")
        .build()

    private class FakeVizioTv(private val held: HeldCertificate) : AutoCloseable {
        val fingerprint = certificateFingerprint(held.certificate)
        val origin: String

        @Volatile var requestLine: String? = null
        @Volatile var requestHeaders: Map<String, String> = emptyMap()
        @Volatile var requestBody: String? = null
        @Volatile var status: Int = 200
        @Volatile var body: String = "{}"
        @Volatile var headers: Map<String, String> = emptyMap()
        val seenLines = java.util.concurrent.CopyOnWriteArrayList<String>()
        val seenHeaders = java.util.concurrent.CopyOnWriteArrayList<Map<String, String>>()

        private val server: SSLServerSocket
        private val thread: Thread

        init {
            val serverCertificates = HandshakeCertificates.Builder().heldCertificate(held).build()
            val sslContext = SSLContext.getInstance("TLS").apply {
                init(arrayOf(serverCertificates.keyManager), null, SecureRandom())
            }
            server = sslContext.serverSocketFactory.createServerSocket(0) as SSLServerSocket
            origin = "https://localhost:${server.localPort}"
            thread = Thread { serve() }
            thread.start()
        }

        private fun serve() {
            while (!server.isClosed) {
                try {
                    (server.accept() as SSLSocket).use { socket ->
                        socket.soTimeout = 10_000
                        val input = socket.getInputStream()
                        val output = socket.getOutputStream()
                        val head = StringBuilder()
                        while (!head.endsWith("\r\n\r\n")) {
                            val byte = input.read()
                            if (byte < 0) return@use
                            head.append(byte.toChar())
                        }
                        val lines = head.toString().split("\r\n")
                        val line = lines.firstOrNull()
                        requestLine = line
                        val parsedHeaders = lines.drop(1).filter { it.contains(':') }.associate { header ->
                            val index = header.indexOf(':')
                            header.substring(0, index).trim() to header.substring(index + 1).trim()
                        }
                        requestHeaders = parsedHeaders
                        if (line != null) {
                            seenLines += line
                            seenHeaders += parsedHeaders
                        }
                        val contentLength = parsedHeaders["Content-Length"]?.toIntOrNull() ?: 0
                        val bytes = ByteArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val count = input.read(bytes, read, contentLength - read)
                            if (count < 0) break
                            read += count
                        }
                        requestBody = String(bytes, 0, read, Charsets.UTF_8)
                        val responseHead = buildString {
                            append("HTTP/1.1 $status ")
                            append(if (status == 200) "OK" else "Status")
                            append("\r\n")
                            headers.forEach { (name, value) -> append("$name: $value\r\n") }
                            append("Content-Length: ")
                            append(body.toByteArray().size)
                            append("\r\nConnection: close\r\n\r\n")
                            append(body)
                        }
                        output.write(responseHead.toByteArray(Charsets.UTF_8))
                        output.flush()
                    }
                } catch (_: Exception) {
                }
            }
        }

        override fun close() {
            runCatching { server.close() }
            thread.join(2_000)
        }
    }
}