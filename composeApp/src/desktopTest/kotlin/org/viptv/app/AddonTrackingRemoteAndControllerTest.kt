package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.IntegrationConnection
import kotlin.test.*

class AddonTrackingRemoteAndControllerTest {
    private class MemoryStore : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

    private fun trackingPayload(
        state: String,
        consented: Boolean = state == "active",
        kids: Boolean = state == "kids_blocked",
        profileEnabled: Boolean = state != "profile_disabled",
        needsReconsent: Boolean = state == "needs_reconsent",
        overlapLinked: Boolean = state == "native_overlap_paused",
        overlapOptIn: Boolean = false,
        scopeFingerprint: String = "fp-v1",
        storedFingerprint: String? = if (consented || needsReconsent) "fp-v0" else null,
        profileId: String = "12",
    ): String {
        val providerJson = if (overlapLinked) "\"simkl\"" else "null"
        val providerNameJson = if (overlapLinked) "\"Simkl\"" else "null"
        val storedFpJson = storedFingerprint?.let { "\"$it\"" } ?: "null"
        return """{"tracking":true,"capability":"Tracking","events":["player","library"],"scope_fingerprint":"$scopeFingerprint","state":"$state","dispatch":${state == "active"},"profile_id":"$profileId","kids":$kids,"profile_enabled":$profileEnabled,"consented":$consented,"native_overlap_opt_in":$overlapOptIn,"consent":{"granted":$consented,"stored":${consented || needsReconsent},"needs_reconsent":$needsReconsent,"covers_current_scope":${consented && !needsReconsent},"scope_fingerprint":$storedFpJson,"native_overlap_opt_in":$overlapOptIn,"updated_at":1700000000},"overlap":{"provider":$providerJson,"provider_name":$providerNameJson,"linked":$overlapLinked,"opt_in":$overlapOptIn,"dispatch_allowed":${!overlapLinked || overlapOptIn}},"provider":$providerJson,"provider_name":$providerNameJson}"""
    }

    private fun integrationsJson(profileId: String = "12") =
        """{"configuration":{"scope":{"connection_id":"server","account_id":"7","profile_id":"$profileId","revision":3},"mode":"Server","name":"Main","browsing_plugin":"stremio","assignments":[{"connection_id":"addon:1","enabled":["Tracking","Sources"]},{"connection_id":"addon:2","enabled":["Tracking"]},{"connection_id":"addon:3","enabled":["Tracking"]},{"connection_id":"addon:4","enabled":["Tracking"]},{"connection_id":"addon:6","enabled":["Tracking"]}]},"connections":[{"id":"addon:1","plugin_id":"stremio","account_id":"7","name":"Tracker Active","enabled":true,"revision":1,"capabilities":["Tracking","Sources"]},{"id":"addon:2","plugin_id":"stremio","account_id":"7","name":"Tracker Off","enabled":true,"revision":1,"capabilities":["Tracking"]},{"id":"addon:3","plugin_id":"stremio","account_id":"7","name":"Tracker Paused","enabled":true,"revision":1,"capabilities":["Tracking"]},{"id":"addon:4","plugin_id":"stremio","account_id":"7","name":"Tracker Simkl","enabled":true,"revision":1,"capabilities":["Tracking"]},{"id":"addon:5","plugin_id":"stremio","account_id":"7","name":"Tracker Disabled","enabled":true,"revision":1,"capabilities":["Tracking"]},{"id":"addon:6","plugin_id":"stremio","account_id":"7","name":"Tracker Kids","enabled":true,"revision":1,"capabilities":["Tracking"]},{"id":"addon:7","plugin_id":"stremio","account_id":"7","name":"Plain Catalog","enabled":true,"revision":1,"capabilities":["Discovery"]}]}"""

    @Test fun previewAndInstallSendTrackingConsentAndOverlapFlags() = runBlocking {
        val postedBodies = EngineRequests<JsonObject>()
        val paths = EngineRequests<String>()
        val client = HttpClient(MockEngine { request ->
            paths += "${request.method.value} ${request.url.encodedPath}"
            when {
                request.url.encodedPath == "/api/addons/preview" -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    postedBodies += body
                    respond(
                        """{"name":"Simkl Scrobbler","id":"org.simkl.addon","version":"1.2.0","resources":["player","library","catalog"],"tracking":{"tracking":true,"capability":"Tracking","events":["player","library"],"scope_fingerprint":"fp-abc","provider":"simkl","provider_name":"Simkl","overlap":{"provider":"simkl","provider_name":"Simkl","linked":true,"opt_in":false,"dispatch_allowed":false},"kids":false,"consent_required":true,"can_install":true}}""",
                        headers = jsonHeaders,
                    )
                }
                request.url.encodedPath == "/api/addons" && request.method == HttpMethod.Post -> {
                    postedBodies += Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    respond("""{"id":1,"name":"Simkl Scrobbler","enabled":true}""", headers = jsonHeaders)
                }
                request.url.encodedPath.endsWith("/integrations") -> respond(integrationsJson(), headers = jsonHeaders)
                else -> respond("""{"items":[],"next_cursor":null}""", headers = jsonHeaders)
            }
        }) { configureTransport() }
        val connection = RemoteConnection("https://watch.example", MemoryStore(), client, browserMode = false)
        val preview = connection.previewAddon("https://tracker.example/manifest.json")
        assertTrue(preview.tracking)
        assertEquals("Simkl Scrobbler", preview.name)
        assertEquals("fp-abc", preview.scopeFingerprint)
        assertTrue(preview.overlap.linked)
        assertEquals("Simkl", preview.providerLabel)
        assertTrue(preview.canInstall)
        assertFalse(preview.kids)

        connection.installAddon(
            "12",
            "https://tracker.example/manifest.json",
            AddonInstallConsent(allowTracking = true, overlapOptIn = true, scopeFingerprint = "fp-abc"),
        )
        assertEquals("https://tracker.example/manifest.json", postedBodies[1]["manifest_url"]?.jsonPrimitive?.content)
        assertEquals(true, postedBodies[1]["allow_tracking"]?.jsonPrimitive?.boolean)
        assertEquals(true, postedBodies[1]["overlap_opt_in"]?.jsonPrimitive?.boolean)
        assertEquals("fp-abc", postedBodies[1]["scope_fingerprint"]?.jsonPrimitive?.content)
        connection.close()
    }

    @Test fun addonsInventoryParsesAllSixTrackingStatesAndIgnoresNonTracking() = runBlocking {
        val client = HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/profiles/12/integrations" -> respond(integrationsJson(), headers = jsonHeaders)
                "/api/addons" -> respond(
                    """{"items":[
                        {"id":1,"name":"Tracker Active","enabled":true,"tracking_state":"active","tracking":${trackingPayload("active")}},
                        {"id":2,"name":"Tracker Off","enabled":true,"tracking_state":"not_sharing","tracking":${trackingPayload("not_sharing")}},
                        {"id":3,"name":"Tracker Paused","enabled":true,"tracking_state":"needs_reconsent","tracking":${trackingPayload("needs_reconsent")}},
                        {"id":4,"name":"Tracker Simkl","enabled":true,"tracking_state":"native_overlap_paused","tracking":${trackingPayload("native_overlap_paused")}},
                        {"id":5,"name":"Tracker Disabled","enabled":true,"tracking_state":"profile_disabled","tracking":${trackingPayload("profile_disabled")}},
                        {"id":6,"name":"Tracker Kids","enabled":true,"tracking_state":"kids_blocked","tracking":${trackingPayload("kids_blocked")}},
                        {"id":7,"name":"Plain Catalog","enabled":true,"tracking_state":null,"tracking":{"tracking":false,"state":null}}
                    ],"next_cursor":null}""",
                    headers = jsonHeaders,
                )
                else -> error("unexpected ${request.url.encodedPath}")
            }
        }) { configureTransport() }
        val connection = RemoteConnection("https://watch.example", MemoryStore(), client, browserMode = false)
        val result = connection.addons("12")
        assertEquals("Receives your watch activity", result.tracking["addon:1"]?.statusLabel())
        assertEquals("Not sharing watch activity", result.tracking["addon:2"]?.statusLabel())
        assertEquals("Watch activity paused", result.tracking["addon:3"]?.statusLabel())
        assertEquals("Off \u2014 Simkl is linked", result.tracking["addon:4"]?.statusLabel())
        assertEquals("Off for this profile", result.tracking["addon:5"]?.statusLabel())
        assertEquals("Off for kids profiles", result.tracking["addon:6"]?.statusLabel())
        assertNull(result.tracking["addon:7"])
        connection.close()
    }

    @Test fun consentTogglePersistsRevertsOnFailureAndRetriesSuccessfully() = runBlocking {
        val requests = EngineRequests<Pair<String, JsonObject>>()
        var failNext = true
        val client = HttpClient(MockEngine { request ->
            if (request.url.encodedPath == "/api/profiles/12/addons/1/tracking-consent" && request.method == HttpMethod.Put) {
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                requests += request.url.encodedPath to body
                if (failNext) {
                    failNext = false
                    respond("""{"error_code":"addon_storage_unavailable","message":"failed"}""", HttpStatusCode.InternalServerError, jsonHeaders)
                } else {
                    val consented = body["consented"]?.jsonPrimitive?.boolean ?: false
                    val state = if (consented) "active" else "not_sharing"
                    respond("""{"id":1,"profile_id":12,"state":"$state","tracking":${trackingPayload(state, consented = consented)}}""", headers = jsonHeaders)
                }
            } else {
                respond(integrationsJson(), headers = jsonHeaders)
            }
        }) { configureTransport() }
        val connection = RemoteConnection("https://watch.example", MemoryStore(), client, browserMode = false)
        val fixture = LocalSetupFixture()
        val controller = ApplicationController(this, fixture.store)
        try {
            controller.connection = connection
            val addon = IntegrationConnection("addon:1", "stremio", "7", null, "Tracker Active", true, 1, listOf(Capability.TRACKING, Capability.SOURCES))
            val initialTracking = AddonTrackingStatus(
                tracking = true,
                events = listOf("player"),
                scopeFingerprint = "fp-v1",
                state = AddonTrackingState.Active,
                dispatch = true,
                profileId = "12",
                profileEnabled = true,
                consented = true,
                consent = AddonTrackingConsent(granted = true, stored = true, coversCurrentScope = true, scopeFingerprint = "fp-v1"),
            )
            controller.mutable.value = ApplicationState(
                screen = Screen.Settings,
                selectedProfile = "12",
                addons = listOf(addon),
                addonsLoaded = true,
                enabledAddonIds = setOf("addon:1"),
                addonTracking = mapOf("addon:1" to initialTracking),
            )

            controller.setAddonTrackingConsent("addon:1", consented = false)
            assertEquals(AddonTrackingState.NotSharing, controller.mutable.value.addonTracking["addon:1"]?.state)
            assertTrue("addon:1" in controller.mutable.value.enabledAddonIds, "revoking consent never disables the add-on for the profile")

            val target = addonTrackingTarget("addon:1")
            waitUntil { !controller.mutable.value.mutations.isPending(target) }
            assertEquals(AddonTrackingState.Active, controller.mutable.value.addonTracking["addon:1"]?.state)
            assertEquals("$ADDON_TRACKING_FAILURE Try again.", controller.mutable.value.mutations.failure(target))

            controller.retryMutation(target)
            waitUntil { !controller.mutable.value.mutations.isPending(target) }
            assertNull(controller.mutable.value.mutations.failure(target))
            assertEquals(AddonTrackingState.NotSharing, controller.mutable.value.addonTracking["addon:1"]?.state)
            assertTrue("addon:1" in controller.mutable.value.enabledAddonIds)
            assertEquals(2, requests.size)
            assertEquals(false, requests[1].second["consented"]?.jsonPrimitive?.boolean)
            assertEquals("fp-v1", requests[1].second["scope_fingerprint"]?.jsonPrimitive?.content)
        } finally {
            connection.close()
            fixture.close(controller)
        }
    }

    @Test fun staleProfileTrackingConsentReplyIsDroppedWhenProfileSwitches() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val client = HttpClient(MockEngine { request ->
            if (request.url.encodedPath == "/api/profiles/12/addons/1/tracking-consent") {
                entered.complete(Unit)
                gate.await()
                respond("""{"id":1,"profile_id":12,"state":"active","tracking":${trackingPayload("active", consented = true, profileId = "12")}}""", headers = jsonHeaders)
            } else {
                respond("""{"items":[],"next_cursor":null}""", headers = jsonHeaders)
            }
        }) { configureTransport() }
        val connection = RemoteConnection("https://watch.example", MemoryStore(), client, browserMode = false)
        val fixture = LocalSetupFixture()
        val controller = ApplicationController(this, fixture.store)
        try {
            controller.connection = connection
            val initialTracking = AddonTrackingStatus(
                tracking = true,
                scopeFingerprint = "fp-v1",
                state = AddonTrackingState.NotSharing,
                profileId = "12",
                profileEnabled = true,
                consented = false,
            )
            controller.mutable.value = ApplicationState(
                screen = Screen.Settings,
                selectedProfile = "12",
                addonsLoaded = true,
                addonTracking = mapOf("addon:1" to initialTracking),
            )
            controller.setAddonTrackingConsent("addon:1", consented = true)
            entered.await()
            controller.mutable.value = controller.mutable.value.enteringHome("99").copy(selectedProfile = "99")
            assertTrue(controller.mutable.value.addonTracking.isEmpty(), "profile switch clears previous profile tracking status")
            assertFalse(controller.mutable.value.addonsLoaded)
            gate.complete(Unit)
            delay(60)
            assertTrue(controller.mutable.value.addonTracking.isEmpty(), "late reply for replaced profile 12 must be dropped")
        } finally {
            gate.complete(Unit)
            connection.close()
            fixture.close(controller)
        }
    }

    @Test fun stremioImportParsersAcceptTrackingResourcesAndCounts() {
        val now = 1_700_000_000_000L
        val addonsJson = Json.parseToJsonElement(
            """{"stage":"addons","preview_id":"abcdef1234567890","profile_id":"12","expires_at":1700003600,"addons":[
                {"item_id":"item12345678901234","name":"Scrobbler","resources":["catalog","meta","stream","subtitles","player","library"],"tracking":true,"tracking_events":["player","library"],"status":"add","reason":null}
            ]}""",
        )
        val parsedAddons = parseAddons(addonsJson, "12", now)
        assertNotNull(parsedAddons)
        assertEquals(1, parsedAddons.addons.size)
        assertTrue(parsedAddons.addons.first().tracking)
        assertEquals(listOf("player", "library"), parsedAddons.addons.first().trackingEvents)
        assertTrue("player" in parsedAddons.addons.first().resources)
        assertTrue("library" in parsedAddons.addons.first().resources)

        val reviewJson = Json.parseToJsonElement(
            """{"stage":"review","preview_id":"abcdef1234567890","profile_id":"12","expires_at":1700003600,"review_revision":1,"addons_to_add":1,"addons_tracking":1,
                "summary":{"source_items":0,"favorites_to_add":0,"progress_to_add":0,"progress_to_update":0,"existing_preserved":0,"already_imported":0,"needs_review":0,"skipped_items":0},
                "review_items":[]}""",
        )
        val parsedReview = parseReview(reviewJson, "12", now)
        assertNotNull(parsedReview)
        assertEquals(1, parsedReview.addonsTracking)
    }

    private suspend fun waitUntil(condition: () -> Boolean) {
        repeat(100) {
            if (condition()) return
            delay(10)
        }
        assertTrue(condition(), "condition did not settle in time")
    }
}
