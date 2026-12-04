package org.viptv.app.connection

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.viptv.app.EngineRequests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClientIdentityHeaderTest {
    private class Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) {}
        override suspend fun clear() {}
    }

    private val seen = EngineRequests<Pair<String, String?>>()

    private fun sharedClient() = HttpClient(MockEngine { request ->
        seen += request.url.toString() to request.headers[VIPTV_CLIENT_HEADER]
        if (request.url.encodedPath == "/addon/redirect")
            respond("", HttpStatusCode.TemporaryRedirect, headersOf(HttpHeaders.Location, "https://addons.example/manifest.json"))
        else respond("""{"error":"no","error_code":"unauthorized"}""", HttpStatusCode.Unauthorized,
            headersOf(HttpHeaders.ContentType, "application/json"))
    }) { configureTransport() }

    @Test fun everyServerRequestCarriesTheClientAndOtherHostsNever() = runBlocking {
        val client = sharedClient()
        val remote = RemoteConnection("https://Header-Check.Example:8443", Store(), client, browserMode = false)
        try {
            runCatching { remote.login("member", "password") }
            client.get("https://header-check.example:8443/api/progress")
            client.post("https://header-check.example:8443/api/playback/heartbeat")
            client.get("https://header-check.example:8443/api/app/update-feed")
            client.get("https://header-check.example:8443/addon/redirect")
            client.get("https://addons.example/catalog.json") { header(VIPTV_CLIENT_HEADER, "android-tv/forged") }
            client.get("https://header-check.example/api/progress")
            client.get("http://header-check.example:8443/api/progress")
        } finally { remote.close() }

        val expected = ViptvClientIdentity.value
        assertTrue(Regex("desktop-(linux|macos|windows)/[0-9A-Za-z.+-]{1,40}").matches(expected), expected)
        val recorded = seen.snapshot()
        val ours = recorded.filter { it.first.lowercase().startsWith("https://header-check.example:8443/") }
        assertEquals(5, ours.size, recorded.toString())
        ours.forEach { assertEquals(expected, it.second, it.first) }
        val others = recorded - ours.toSet()
        assertEquals(4, others.size, recorded.toString())
        others.forEach { assertNull(it.second, it.first) }
    }

    @Test fun versionKeepsOnlyTheAllowedCharacters() {
        assertEquals("android-tv/0.1.2589+b006f28", clientIdentity(ClientPlatform.AndroidTv, "0.1.2589+b006f28"))
        assertEquals("android-phone/0.1.0experiment", clientIdentity(ClientPlatform.AndroidPhone, "0.1.0 experiment\n"))
        assertEquals("web/unknown", clientIdentity(ClientPlatform.Web, "ü/ "))
        assertEquals(40, clientIdentity(ClientPlatform.Ios, "1".repeat(60)).substringAfter('/').length)
    }
}
