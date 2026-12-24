package org.viptv.app.state

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.downloads.AndroidNetworkState
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.MemoryFiles
import org.viptv.app.downloads.downloadId
import org.viptv.app.features.downloads.OFFLINE_ACTION_REASON
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.viptv.app.WAIT_TIMEOUT
import org.viptv.app.EngineRequests

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class VpnNetworkOfflineTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val connectivity get() = context.getSystemService(ConnectivityManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val requests = EngineRequests<String>()
    @Volatile private var serverUp = true
    private val store = object : RemoteSessionStore {
        override suspend fun read() = SavedRemoteSession("https://watch.example", "r1")
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
        override suspend fun lastProfile() = Profile("12", "Me", null)
    }
    private val downloaded = card("tt1")
    private val streamed = card("tt2")
    private val client get() = HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        requests += path
        if (!serverUp) throw IOException("connection refused")
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        when (path) {
            "/api/auth/device/refresh" -> respond("""{"access_token":"a1","refresh_token":"r1"}""", HttpStatusCode.OK, json)
            "/api/bootstrap" -> respond("""{"identity":{"profiles":[{"id":"12","name":"Me"}],"profile_id":"12"},"home":null}""", HttpStatusCode.OK, json)
            else -> respond("{}", HttpStatusCode.OK, json)
        }
    }) { configureTransport() }

    @Before fun alwaysOnVpnWithoutInternetCapability() {
        shadowOf(context).grantPermissions(android.Manifest.permission.ACCESS_NETWORK_STATE)
        val vpn = ShadowNetworkCapabilities.newInstance()
        shadowOf(vpn).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        listOf(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED, NetworkCapabilities.NET_CAPABILITY_TRUSTED,
            NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .forEach { shadowOf(vpn).addCapability(it) }
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, vpn)
    }

    @After fun stop() = scope.cancel()

    private fun underlyingWifi() {
        val wifi = ShadowNetworkCapabilities.newInstance()
        shadowOf(wifi).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET, NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
            NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .forEach { shadowOf(wifi).addCapability(it) }
        connectivity.allNetworks.filter { it != connectivity.activeNetwork }.forEach { shadowOf(connectivity).setNetworkCapabilities(it, wifi) }
        assertTrue(connectivity.allNetworks.size > 1, "the VPN runs over another network")
    }

    private fun noUnderlyingNetwork() =
        connectivity.allNetworks.filter { it != connectivity.activeNetwork }.forEach { shadowOf(connectivity).removeNetwork(it) }

    @Test fun theVpnReadsAsTheNetworkItRunsOver() {
        underlyingWifi()
        val state = AndroidNetworkState(context)
        assertEquals(DownloadNetwork.Unmetered, state.kind.value)
        assertTrue(state.validated.value)
    }

    @Test fun streamingIsNotBlockedBehindTheVpn() = runBlocking<Unit> {
        underlyingWifi()
        val app = controller()
        app.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        app.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12")
        delay(200)
        assertFalse(app.state.value.offline, "the app is online behind the VPN")
        assertTrue(app.downloadsOnline())

        requests.clear()
        app.playTitle(streamed)
        delay(200)
        assertNotEquals(OFFLINE_ACTION_REASON, app.state.value.notice?.text)
        assertTrue(requests.isNotEmpty(), "playback asks the server for the title")
    }

    @Test fun aColdStartBehindTheVpnOpensHome() = runBlocking<Unit> {
        underlyingWifi()
        val app = controller()
        app.restore()
        val home = withTimeout(WAIT_TIMEOUT) { app.state.first { it.selectedProfile == "12" && !it.starting } }
        assertEquals(Screen.Home, home.screen)
        assertFalse(home.offlineSession)
    }

    @Test fun retryReconnectsWhenThePlatformReportsNoNetwork() = runBlocking<Unit> {
        noUnderlyingNetwork()
        serverUp = false
        val app = controller()
        assertEquals(DownloadNetwork.None, app.downloadEngine!!.network.value)
        app.restore()
        val offline = withTimeout(WAIT_TIMEOUT) { app.state.first { it.screen == Screen.Downloads && !it.starting } }
        assertTrue(offline.offline)

        serverUp = true
        app.retryConnection()
        val restored = withTimeout(WAIT_TIMEOUT) { app.state.first { it.selectedProfile == "12" && !it.offline } }
        assertEquals(Screen.Home, restored.screen, "a server that answers overrides the platform's network state")
        assertFalse(restored.offlineSession)
        assertTrue(app.downloadsOnline())
    }

    private fun controller(): ApplicationController {
        val network = AndroidNetworkState(context)
        val files = MemoryFiles()
        val record = DownloadRecord(downloadId("12", downloaded), "12", downloaded, "Film", DownloadState.Completed,
            bytesDone = 10, bytesTotal = 10, url = "https://cdn.test/1", addedAtMillis = 1)
        files.write(record.fileName, ByteArray(10))
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record))))
        val engine = DownloadEngine(files, client, network.kind, scope, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10,
            validated = network.validated)
        return ApplicationController(scope, store, remoteFactory = { origin, storage -> RemoteConnection(origin, storage, client, browserMode = false) },
            reconnectDelays = listOf(60_000L), downloads = engine)
    }

    private fun card(id: String) = Card(MediaIdentity(id, "movie", emptyList()), provider_id = "catalog", title = id, badges = emptyList())
}
