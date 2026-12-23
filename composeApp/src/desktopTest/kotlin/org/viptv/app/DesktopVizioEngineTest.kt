package org.viptv.app

import coil3.PlatformContext
import java.io.IOException
import java.util.UUID
import java.util.prefs.Preferences
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.viptv.app.features.remote.DesktopVizioRemoteEngine
import org.viptv.app.features.remote.vizioRemoteEngine
import org.viptv.app.features.settings.DesktopInterfaceAddress
import org.viptv.app.features.settings.DesktopVizioSetupEngine
import org.viptv.app.features.settings.VizioNoLocalNetwork
import org.viptv.app.features.settings.VizioPairProblem
import org.viptv.app.features.settings.VizioPairResult
import org.viptv.app.features.settings.VizioPairStart
import org.viptv.app.features.settings.VizioTv
import org.viptv.app.features.settings.desktopLocalSubnets
import org.viptv.app.features.settings.vizioSetupEngine
import org.viptv.app.smartcast.DesktopSmartCastTokenStore
import org.viptv.app.smartcast.NativeSmartCastDriver
import org.viptv.app.smartcast.SmartCastClient
import org.viptv.app.smartcast.SmartCastCredentialStore
import org.viptv.app.smartcast.SmartCastDiscovery
import org.viptv.app.smartcast.SmartCastDriver
import org.viptv.app.smartcast.SmartCastExchange
import org.viptv.app.smartcast.SmartCastHttpResponse
import org.viptv.app.smartcast.SmartCastNative
import org.viptv.app.smartcast.SmartCastTransport
import org.viptv.app.smartcast.VizioCandidatesResult
import org.viptv.app.smartcast.VizioRequestResult
import org.viptv.app.smartcast.VizioResponseResult
import org.viptv.app.smartcast.desktopSmartCastDeviceId
import org.viptv.app.smartcast.desktopSmartCastDeviceName
import org.viptv.engine.wire.VizioControllerOutput
import org.viptv.engine.wire.VizioControllerOutputKind
import org.viptv.engine.wire.VizioDiscoveryCandidate
import org.viptv.engine.wire.VizioFailure
import org.viptv.engine.wire.VizioFailureKind
import org.viptv.engine.wire.VizioHttpMethod
import org.viptv.engine.wire.VizioPairingChallenge
import org.viptv.engine.wire.VizioPlatformSupport
import org.viptv.engine.wire.VizioRequest
import org.viptv.engine.wire.VizioTransportSupport
import uniffi.viptv_core.SecretStore
import kotlin.test.*

class DesktopVizioEngineTest {
    private val origin = "https://192.168.1.20:7345"
    private val tv = VizioTv("Living Room", origin, "V4K55X-0804")
    private val pinHex = "ab".repeat(32)

    private class MemorySecrets : SecretStore {
        val entries = mutableMapOf<String, String>()
        override fun get(key: String): String? = entries[key]
        override fun put(key: String, value: String) { entries[key] = value }
        override fun remove(key: String) { entries.remove(key) }
    }

    private class FakeDriver(responses: List<VizioControllerOutput>) : SmartCastDriver {
        private val queue = ArrayDeque(responses)
        val started = RecordedList<Pair<String, String>>()
        var credentialValue: String? = null
        var closed = false

        override fun start(operation: String, input: String): VizioControllerOutput {
            started += operation to input
            return queue.removeFirst()
        }

        override fun resolve(requestId: UInt, status: Int, body: String): VizioControllerOutput = queue.removeFirst()
        override fun reject(requestId: UInt): VizioControllerOutput = queue.removeFirst()
        override fun cancel() = Unit
        override fun credential(): String? = credentialValue
        override fun clearCredential() { credentialValue = null }
        override fun close() { closed = true }
    }

    private class FakeExchange(
        override val observedFingerprint: String? = null,
        private val respond: (VizioRequest) -> SmartCastHttpResponse = { SmartCastHttpResponse(200, "{}") },
    ) : SmartCastExchange {
        override suspend fun execute(request: VizioRequest): SmartCastHttpResponse = respond(request)
    }

    private class FakeNative(private val candidatesBySubnet: Map<String, List<VizioDiscoveryCandidate>>) : SmartCastNative {
        override fun discoveryCandidates(subnet: String): VizioCandidatesResult =
            VizioCandidatesResult.Ok(candidatesBySubnet[subnet].orEmpty())
        override fun deviceinfoName(body: String): String = "Vizio TV"
        override fun platformSupport(platform: String) = VizioPlatformSupport(true, VizioTransportSupport.NATIVE, "ok")
        override fun planRequest(operation: String, input: String) =
            VizioRequestResult.Err(VizioFailure(VizioFailureKind.INVALIDINPUT, "unused", false, null))
        override fun parseResponse(status: Int, body: String, allowStatusless: Boolean) =
            VizioResponseResult.Err(VizioFailure(VizioFailureKind.INVALIDINPUT, "unused", false, null))
    }

    private fun complete(result: Map<String, JsonElement>? = null, credentialChanged: Boolean = false) =
        VizioControllerOutput(VizioControllerOutputKind.COMPLETE, null, null, result, null, credentialChanged)

    private fun error(kind: VizioFailureKind) = VizioControllerOutput(
        VizioControllerOutputKind.ERROR, null, null, null,
        VizioFailure(kind, "failed", false, null), false,
    )

    @Test fun desktopProvidesSetupAndRemoteEngines() {
        assertNotNull(vizioSetupEngine(PlatformContext.INSTANCE), "Desktop provides a Vizio setup engine")
        val remote = vizioRemoteEngine(PlatformContext.INSTANCE, origin)
        assertNotNull(remote, "Desktop provides a Vizio remote engine")
        remote.close()
    }

    @Test fun desktopLocalSubnetsPreferPhysicalLanAndFilterInvalidAddresses() {
        val subnets = desktopLocalSubnets(sequenceOf(
            DesktopInterfaceAddress("lo", "127.0.0.1"),
            DesktopInterfaceAddress("eth0", "169.254.10.2"),
            DesktopInterfaceAddress("eth0", "8.8.8.8"),
            DesktopInterfaceAddress("docker0", "172.17.0.1"),
            DesktopInterfaceAddress("tailscale0", "100.64.0.1"),
            DesktopInterfaceAddress("wlp2s0", "192.168.1.42"),
            DesktopInterfaceAddress("enp3s0", "192.168.1.99"),
            DesktopInterfaceAddress("enp4s0", "10.0.5.12"),
        ))
        assertEquals(listOf("192.168.1", "10.0.5"), subnets)

        val fallbackOnly = desktopLocalSubnets(sequenceOf(
            DesktopInterfaceAddress("docker0", "172.17.0.1"),
            DesktopInterfaceAddress("br-abc", "172.18.0.1"),
        ))
        assertEquals(listOf("172.17.0", "172.18.0"), fallbackOnly)

        val none = desktopLocalSubnets(sequenceOf(
            DesktopInterfaceAddress("lo", "127.0.0.1"),
            DesktopInterfaceAddress("wan0", "203.0.113.5"),
        ))
        assertEquals(emptyList(), none)
    }

    @Test fun desktopSmartCastTokenStoreRoundTripsValidatesAndClears() {
        val secrets = MemorySecrets()
        val store = DesktopSmartCastTokenStore { secrets }

        assertNull(store.loadToken(origin))
        assertNull(store.loadCertificatePin(origin))

        store.saveToken(origin, "auth-token-123")
        store.saveCertificatePin(origin, pinHex)

        assertEquals("auth-token-123", store.loadToken(origin))
        assertEquals(pinHex, store.loadCertificatePin(origin))
        assertTrue(secrets.entries.keys.none { it.contains(origin) }, "Keys hash the TV origin")

        assertFailsWith<IllegalArgumentException> { store.saveToken(origin, "") }
        assertFailsWith<IllegalArgumentException> { store.saveToken(origin, "bad\ntoken") }
        assertFailsWith<IllegalArgumentException> { store.saveCertificatePin(origin, "not-a-sha256") }

        store.clear(origin)
        assertNull(store.loadToken(origin))
        assertNull(store.loadCertificatePin(origin))
    }

    @Test fun desktopSmartCastDeviceIdPersistsOneStableUuid() {
        val node = Preferences.userRoot().node("org/viptv/app/test/smartcast-${UUID.randomUUID()}")
        try {
            val first = desktopSmartCastDeviceId(node)
            val second = desktopSmartCastDeviceId(node)
            assertEquals(first, second)
            assertNotNull(runCatching { UUID.fromString(first) }.getOrNull())
        } finally {
            runCatching { node.removeNode() }
        }
    }

    @Test fun setupEngineSearchThrowsWithoutLocalNetworkAndDeduplicatesAcrossSubnets() = runTest {
        val noNet = DesktopVizioSetupEngine(
            injectedDiscovery = SmartCastDiscovery(FakeNative(emptyMap()), probeOrigin = { null }),
            localSubnets = { emptyList() },
        )
        assertFailsWith<VizioNoLocalNetwork> { noNet.search(16) {} }

        val candidates = mapOf(
            "192.168.1" to listOf(
                VizioDiscoveryCandidate("192.168.1.20:7345", 7345),
                VizioDiscoveryCandidate("192.168.1.21:7345", 7345),
            ),
            "10.0.5" to listOf(
                VizioDiscoveryCandidate("10.0.5.30:7345", 7345),
            ),
        )
        val discovery = SmartCastDiscovery(FakeNative(candidates), probeOrigin = { probed ->
            VizioTv("TV-${probed.substringAfterLast('.')}", probed)
        })
        val engine = DesktopVizioSetupEngine(
            injectedDiscovery = discovery,
            localSubnets = { listOf("192.168.1", "10.0.5") },
        )
        val found = mutableListOf<VizioTv>()
        engine.search(limit = 2) { found += it }
        assertEquals(2, found.size)
        assertEquals(2, found.map { it.origin }.distinct().size)

        val probed = engine.probe("192.168.1.20")
        assertNotNull(probed)
        assertEquals("https://192.168.1.20:7345", probed.origin)
    }

    @Test fun setupEnginePairsAndCancelsUsingSharedSmartCastClient() = runTest {
        val secrets = MemorySecrets()
        val tokenStore = DesktopSmartCastTokenStore { secrets }
        val drivers = mutableListOf<FakeDriver>()
        val createdDeviceNames = mutableListOf<String>()
        val createdDeviceIds = mutableListOf<String>()
        val nextDriver = ArrayDeque<FakeDriver>()

        fun makeClient(tvOrigin: String, deviceId: String, deviceName: String, store: SmartCastCredentialStore, pinCertificate: Boolean): SmartCastClient {
            assertFalse(pinCertificate, "Pairing establishes the pin")
            createdDeviceIds += deviceId
            createdDeviceNames += deviceName
            val driver = nextDriver.removeFirst()
            drivers += driver
            return SmartCastClient(tvOrigin, FakeExchange(observedFingerprint = pinHex), driver, store)
        }

        val engine = DesktopVizioSetupEngine(
            injectedDiscovery = SmartCastDiscovery(FakeNative(emptyMap()), probeOrigin = { null }),
            tokens = tokenStore,
            deviceIdProvider = { "desktop-test-id" },
            clientFactory = ::makeClient,
        )

        // beginPair succeeds
        nextDriver += FakeDriver(listOf(complete(buildJsonObject { put("challengeType", 1); put("token", 777L) })))
        val challenge = VizioPairingChallenge(1, 777L)
        assertEquals(VizioPairStart.Ready(challenge), engine.beginPair(tv))
        assertTrue(drivers.last().closed)
        assertEquals(listOf("beginPair" to "{}"), drivers.last().started)

        // finishPair succeeds and persists token + certificate pin
        val finishDriver = FakeDriver(listOf(complete(credentialChanged = true))).apply { credentialValue = "paired-token" }
        nextDriver += finishDriver
        val paired = engine.finishPair(tv, challenge, "1234")
        assertEquals(VizioPairResult.Paired, paired)
        assertTrue(finishDriver.closed)
        assertEquals("paired-token", tokenStore.loadToken(origin))
        assertEquals(pinHex, tokenStore.loadCertificatePin(origin))

        // finishPair rejected on wrong PIN
        nextDriver += FakeDriver(listOf(error(VizioFailureKind.INVALIDPARAMETER)))
        assertEquals(VizioPairResult.Rejected, engine.finishPair(tv, challenge, "0000"))

        // finishPair failed on transport error
        nextDriver += FakeDriver(listOf(error(VizioFailureKind.TRANSPORT)))
        assertEquals(VizioPairResult.Failed(VizioPairProblem.Unreachable), engine.finishPair(tv, challenge, "9999"))

        // cancelPair closes client
        val cancelDriver = FakeDriver(listOf(complete()))
        nextDriver += cancelDriver
        engine.cancelPair(tv)
        assertTrue(cancelDriver.closed)
        assertEquals(listOf("cancelPair" to "{}"), cancelDriver.started)

        assertTrue(createdDeviceIds.all { it == "desktop-test-id" })
        assertTrue(createdDeviceNames.all { it == desktopSmartCastDeviceName })
    }

    private fun coreEngine(
        store: SmartCastCredentialStore = DesktopSmartCastTokenStore { MemorySecrets() },
        pinned: MutableList<Boolean> = mutableListOf(),
        discovered: Map<String, String> = emptyMap(),
        respond: (VizioRequest) -> SmartCastHttpResponse,
    ) = DesktopVizioSetupEngine(
        injectedDiscovery = SmartCastDiscovery(
            FakeNative(mapOf("192.168.1" to discovered.keys.map { VizioDiscoveryCandidate(it.removePrefix("https://"), 7345) })),
            probeOrigin = { origin -> discovered[origin]?.let { VizioTv(it, origin) } },
        ),
        localSubnets = { listOf("192.168.1") },
        tokens = store,
        deviceIdProvider = { "desktop-test-id" },
        clientFactory = { tvOrigin, deviceId, deviceName, tokenStore, pinCertificate ->
            pinned += pinCertificate
            val config = buildJsonObject {
                put("host", tvOrigin); put("deviceId", deviceId); put("deviceName", deviceName); put("timeoutMillis", 1_000)
                tokenStore.loadToken(tvOrigin)?.let { put("authToken", it) }
            }
            SmartCastClient(tvOrigin, FakeExchange(respond = respond), NativeSmartCastDriver(config.toString()), tokenStore)
        },
    )

    private fun status(result: String) =
        SmartCastHttpResponse(200, """{"STATUS":{"RESULT":"$result","DETAIL":"$result"}}""")

    @Test fun aRefusedPairingKeepsTheReasonTheTvGave() = runTest {
        val reasons = mapOf(
            "TOO_MANY_PAIRED_DEVICES" to VizioPairProblem.TooManyDevices,
            "BLOCKED" to VizioPairProblem.Busy,
            "MAX_CHALLENGES_EXCEEDED" to VizioPairProblem.Busy,
            "FAILURE" to VizioPairProblem.Refused,
        )
        val challenge = VizioPairingChallenge(1, 777L)
        for ((result, problem) in reasons) {
            val engine = coreEngine { status(result) }
            assertEquals(VizioPairStart.Failed(problem), engine.beginPair(tv), result)
            assertEquals(VizioPairResult.Failed(problem), engine.finishPair(tv, challenge, "1234"), result)
        }
        val silent = coreEngine { throw IOException("no answer") }
        assertEquals(VizioPairStart.Failed(VizioPairProblem.Unreachable), silent.beginPair(tv))
        assertEquals(VizioPairResult.Failed(VizioPairProblem.Unreachable), silent.finishPair(tv, challenge, "1234"))
    }

    @Test fun unpairingClearsTheCredentialsFirstAndAsksThePinnedTvOnce() = runTest {
        val store = DesktopSmartCastTokenStore { MemorySecrets() }
            .also { it.saveToken(origin, "paired-token"); it.saveCertificatePin(origin, pinHex) }
        val requests = RecordedList<VizioRequest>()
        val storedWhileAsking = RecordedList<String?>()
        val pinned = mutableListOf<Boolean>()
        val engine = coreEngine(store, pinned) { request ->
            requests += request
            storedWhileAsking += store.loadToken(origin)
            status("SUCCESS")
        }

        engine.unpair(tv)

        assertEquals(listOf(true), pinned, "The token only goes to the TV that was paired")
        val request = requests.single()
        assertEquals(VizioHttpMethod.PUT, request.method)
        assertEquals("$origin/pairing/unpair", request.url)
        assertEquals("paired-token", request.headers["AUTH"])
        assertEquals("desktop-test-id", request.body?.get("DEVICE_ID")?.jsonPrimitive?.content)
        assertEquals(listOf<String?>(null), storedWhileAsking)
        assertNull(store.loadToken(origin))
        assertNull(store.loadCertificatePin(origin))

        engine.unpair(tv)
        assertEquals(1, requests.size, "Without a token there is nothing to unpair")
    }

    @Test fun aTvThatIsOffIsForgottenToo() = runTest {
        val store = DesktopSmartCastTokenStore { MemorySecrets() }
            .also { it.saveToken(origin, "paired-token"); it.saveCertificatePin(origin, pinHex) }
        coreEngine(store) { throw IOException("no answer") }.unpair(tv)
        assertNull(store.loadToken(origin))
        assertNull(store.loadCertificatePin(origin))
    }

    private val newOrigin = "https://192.168.1.44:7345"
    private val otherOrigin = "https://192.168.1.45:7345"

    private fun pairedStore() = DesktopSmartCastTokenStore(MemorySecrets().let { secrets -> { secrets } })
        .also { it.saveToken(origin, "paired-token"); it.saveCertificatePin(origin, pinHex) }

    @Test fun aTvAtANewAddressTakesItsTokenAndPinAlong() = runBlocking<Unit> {
        val store = pairedStore()
        val pinned = mutableListOf<Boolean>()
        val engine = coreEngine(store, pinned, mapOf(otherOrigin to "Living Room", newOrigin to "Living Room")) { request ->
            if (request.url.startsWith(otherOrigin)) throw IOException("another certificate")
            assertEquals("paired-token", request.headers["AUTH"])
            status("SUCCESS")
        }
        val moves = mutableListOf<VizioTv>()

        assertTrue(engine.relocate(tv) { found ->
            assertEquals("paired-token", store.loadToken(found.origin), "The new address works before the entry points at it")
            assertEquals("paired-token", store.loadToken(origin), "The old address is dropped last")
            moves += found; true
        })

        assertEquals(listOf(VizioTv("Living Room", newOrigin)), moves)
        assertEquals("paired-token", store.loadToken(newOrigin))
        assertEquals(pinHex, store.loadCertificatePin(newOrigin))
        assertNull(store.loadToken(origin))
        assertNull(store.loadCertificatePin(origin))
        assertNull(store.loadToken(otherOrigin))
        assertTrue(pinned.isNotEmpty() && pinned.all { it }, "Every candidate is held to the stored pin")
    }

    @Test fun aTvThatRefusesTheTokenIsNotTakenForThePairedOne() = runBlocking<Unit> {
        val store = pairedStore()
        val engine = coreEngine(store, discovered = mapOf(newOrigin to "Living Room")) { status("REQUIRES_PAIRING") }
        assertFalse(engine.relocate(tv) { fail("nothing may move") })
        assertEquals("paired-token", store.loadToken(origin))
        assertNull(store.loadToken(newOrigin))
    }

    @Test fun withoutAStoredPinNoTvIsAskedAnything() = runBlocking<Unit> {
        val store = DesktopSmartCastTokenStore(MemorySecrets().let { secrets -> { secrets } }).also { it.saveToken(origin, "paired-token") }
        val requests = RecordedList<VizioRequest>()
        val engine = coreEngine(store, discovered = mapOf(newOrigin to "Living Room")) { requests += it; status("SUCCESS") }
        assertFalse(engine.relocate(tv) { fail("nothing may move") })
        assertTrue(requests.isEmpty())
    }

    @Test fun refreshReadsThePairedTvNameAndModelOverThePinnedConnection() = runBlocking<Unit> {
        val store = pairedStore()
        val pinned = mutableListOf<Boolean>()
        val requests = RecordedList<VizioRequest>()
        val deviceInfo = """{"STATUS":{"RESULT":"SUCCESS","DETAIL":"Success"},"ITEMS":[{"NAME":"VIZIO Device Info","CNAME":"deviceinfo","TYPE":"T_VIZIO_DEVICE_INFO_V1","VALUE":{"MODEL_NAME":"V4K65X-0804","CAST_NAME":"Living Room 65"}}]}"""
        val engine = coreEngine(store, pinned) { request ->
            requests += request
            if (request.url.endsWith("/state/device/deviceinfo")) SmartCastHttpResponse(200, deviceInfo) else status("SUCCESS")
        }

        assertEquals(VizioTv("Living Room 65", origin, "V4K65X-0804"), engine.refresh(tv))
        assertEquals(listOf(true), pinned, "The refresh is held to the stored pin")
        assertEquals(listOf("$origin/state/device/power_mode", "$origin/state/device/deviceinfo"), requests.map { it.url })
        assertEquals("paired-token", requests.first().headers["AUTH"])
    }

    @Test fun refreshOfAnotherVizioAtTheAddressIsOffline() = runBlocking<Unit> {
        val store = pairedStore()
        val pinned = mutableListOf<Boolean>()
        val requests = RecordedList<String>()
        val engine = coreEngine(store, pinned) { request ->
            requests += request.url
            throw IOException("another certificate")
        }

        assertNull(engine.refresh(tv))
        assertEquals(listOf(true), pinned)
        assertEquals(listOf("$origin/state/device/power_mode"), requests.toList(), "Only the pinned proof is tried")
    }

    @Test fun refreshWithoutAStoredPinAsksTheTvNothing() = runBlocking<Unit> {
        val store = DesktopSmartCastTokenStore { MemorySecrets() }.also { it.saveToken(origin, "paired-token") }
        val pinned = mutableListOf<Boolean>()
        val requests = RecordedList<VizioRequest>()
        val engine = coreEngine(store, pinned) { requests += it; status("SUCCESS") }

        assertNull(engine.refresh(tv))
        assertTrue(pinned.isEmpty(), "No pinned connection without a stored pin")
        assertTrue(requests.isEmpty(), "No request reaches the address")
    }

    @Test fun aTvForgottenWhileItMovesLeavesNoCredentials() = runBlocking<Unit> {
        val store = pairedStore()
        val engine = coreEngine(store, discovered = mapOf(newOrigin to "Living Room")) { status("SUCCESS") }
        assertFalse(engine.relocate(tv) { store.clear(origin); false })
        assertNull(store.loadToken(origin))
        assertNull(store.loadToken(newOrigin))
        assertNull(store.loadCertificatePin(newOrigin))
    }

    @Test fun aTvThatCameBackAtItsOwnAddressKeepsItsCredentials() = runBlocking<Unit> {
        val store = pairedStore()
        val engine = coreEngine(store, discovered = mapOf(origin to "Living Room")) { status("SUCCESS") }
        assertTrue(engine.relocate(tv) { true })
        assertEquals("paired-token", store.loadToken(origin))
        assertEquals(pinHex, store.loadCertificatePin(origin))
    }

    @Test fun remoteEngineForwardsOperationsAndClosesClient() = runTest {
        val driver = FakeDriver(listOf(complete(), complete()))
        val store = DesktopSmartCastTokenStore { MemorySecrets() }
        val client = SmartCastClient(origin, FakeExchange(), driver, store)
        val remote = DesktopVizioRemoteEngine(client)

        assertEquals(VizioControllerOutputKind.COMPLETE, remote.run("pingAuth", JsonObject(emptyMap())).kind)
        val keyInput = buildJsonObject { put("key", "OK") }
        assertEquals(VizioControllerOutputKind.COMPLETE, remote.run("key", keyInput).kind)
        assertEquals(listOf("pingAuth" to "{}", "key" to """{"key":"OK"}"""), driver.started)

        remote.close()
        assertTrue(driver.closed)
    }

    @Test fun smartCastTransportGuardsOriginAndSchemeOnDesktop() = runTest {
        val transport = SmartCastTransport(origin)
        assertEquals("https://192.168.1.20:7345", SmartCastTransport.canonicalOrigin("192.168.1.20"))
        assertEquals("https://192.168.1.20:9000", SmartCastTransport.canonicalOrigin("192.168.1.20:9000"))
        assertFailsWith<IllegalArgumentException> {
            transport.execute(VizioRequest(VizioHttpMethod.GET, "https://192.168.1.21:7345/ping", emptyMap(), null, 1_000, 1024))
        }
        assertFailsWith<IllegalArgumentException> {
            transport.execute(VizioRequest(VizioHttpMethod.GET, "http://192.168.1.20:7345/ping", emptyMap(), null, 1_000, 1024))
        }
    }
}
