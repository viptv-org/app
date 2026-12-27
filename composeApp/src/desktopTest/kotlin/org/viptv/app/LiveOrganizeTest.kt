package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.HttpRequestData
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Rule
import org.viptv.app.connection.*
import org.viptv.app.features.live.*
import org.viptv.app.images.ConfigureImageLoading
import org.viptv.app.state.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.engine.wire.LiveChannel as WireLiveChannel
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.LiveQuery
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class LiveOrganizeTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun connections() = listOf(
        IntegrationConnection("xtream:1", "xtream", "local", "1", "Alpha IPTV", true, 0, listOf(Capability.LIVETV)),
        IntegrationConnection("xtream:2", "xtream", "local", "1", "Beta IPTV", true, 0, listOf(Capability.LIVETV)),
    )

    private fun wireChannel(
        id: String,
        connectionId: String,
        title: String = id,
        sourceCount: Long? = null,
        qualityLabel: String? = null,
        health: String? = null,
    ) = WireLiveChannel(
        id = id,
        connection_id = connectionId,
        card = Card(MediaIdentity(id, "live", emptyList()), provider_id = connectionId, title = title, badges = emptyList()),
        source_count = sourceCount,
        quality_label = qualityLabel,
        health = health,
    )

    private inner class Fixture(
        scope: CoroutineScope,
        scheduler: TestCoroutineScheduler,
        initialPage: LivePage? = LivePage(
            channels = listOf(wireChannel("ch1", "xtream:1", "ESPN")),
            groups = emptyList(),
            connections = connections(),
            complete = true,
            availability = Availability.AVAILABLE,
        ),
        reply: suspend (HttpRequestData) -> String,
    ) {
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(scheduler)
                addHandler { request ->
                    respond(reply(request), HttpStatusCode.OK, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }
            }
            configureTransport()
        }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(scope, store).also {
            it.connection = remote
            it.mutable.value = ApplicationState(
                screen = Screen.Live,
                selectedProfile = "1",
                accountAccess = AccountAccess("owner", true),
                livePage = initialPage,
                liveFavoritesAvailable = true,
            )
        }

        fun close() {
            controller.job?.cancel()
            controller.liveGuideJob?.cancel()
            controller.liveGuideBatchJob?.cancel()
            controller.writes.jobs { true }.forEach { it.cancel() }
            remote.close()
        }
    }

    @Test fun remoteLiveOrganizeParsesAllEightEndpointGroups() = runTest {
        val calls = EngineRequests<String>()
        val bodies = EngineRequests<String>()
        val f = Fixture(this, testScheduler) { request ->
            val key = "${request.method.value} ${request.url.encodedPath}"
            calls += key
            (request.body as? TextContent)?.text?.let { bodies += it }
            when (key) {
                "GET /api/iptv/live/settings" ->
                    """{"mode":"raw","active_lineup_id":null,"combine_sources":true,"auto_epg_heal":false}"""
                "PUT /api/iptv/live/settings" ->
                    """{"mode":"lineup","active_lineup_id":"us-combined","combine_sources":true,"auto_epg_heal":true}"""
                "GET /api/iptv/live/categories" ->
                    """{"items":[{"source_id":"xtream:1","source_name":"Alpha IPTV","category_id":"c1","name":"US Sports","custom_name":"Sports","channel_count":115,"is_adult":false,"hidden":false,"sort_order":1},{"source_id":"xtream:2","source_name":"Beta IPTV","category_id":"c2","name":"XXX Adult","custom_name":null,"channel_count":40,"is_adult":true,"hidden":true,"sort_order":2}]}"""
                "PUT /api/iptv/live/categories" ->
                    """{"items":[{"source_id":"xtream:1","source_name":"Alpha IPTV","category_id":"c1","name":"US Sports","custom_name":"Sports","channel_count":115,"is_adult":false,"hidden":true,"sort_order":1}]}"""
                "GET /api/iptv/live/lineups" ->
                    """{"presets":[{"id":"us-combined","name":"US Combined","country":"US","description":"Major US cable & broadcast","channel_count":477,"category_count":14}],"custom_categories":[{"id":7,"name":"Weekend Sports","sort_order":0,"channel_count":12}]}"""
                "POST /api/iptv/live/lineups/preview", "POST /api/iptv/live/lineups/apply" ->
                    """{"lineup_id":"us-combined","matched_channels":342,"total_lineup_channels":477,"matched_streams":1248,"categories":[{"name":"Sports","matched":44,"total":50}],"samples":[{"channel_number":206,"channel_name":"ESPN","category_name":"Sports","streams":[{"source_id":"xtream:1","stream_name":"US| ESPN FHD","method":"exact","score":100,"quality":"FHD"},{"source_id":"xtream:2","stream_name":"AM USA ESPN 4K","method":"exact","score":98,"quality":"4K"}]}]}"""
                "POST /api/iptv/live/custom-categories" ->
                    """{"id":8,"name":"News Mix","sort_order":1,"channel_count":0}"""
                "PATCH /api/iptv/live/custom-categories/8" ->
                    """{"id":8,"name":"Top News","sort_order":2,"channel_count":0}"""
                "DELETE /api/iptv/live/custom-categories/8" -> """{}"""
                "PUT /api/iptv/live/custom-categories/7/channels" -> """{}"""
                "POST /api/iptv/live/health-check" ->
                    """{"state":"running","checked":12,"total":100,"alive":10,"dead":1,"skipped":1,"started_at":1700000000,"finished_at":null}"""
                "GET /api/iptv/live/health-check" ->
                    """{"state":"completed","checked":100,"total":100,"alive":92,"dead":5,"skipped":3,"started_at":1700000000,"finished_at":1700000045}"""
                "POST /api/iptv/live/epg-heal" ->
                    """{"scanned":320,"missing_before":45,"healed":38,"remaining_missing":7,"samples":[{"channel_id":"ch1","channel_name":"ESPN","old_epg_id":null,"new_epg_id":"ESPN.us","source":"xtream:1","method":"exact","score":100}]}"""
                "PUT /api/iptv/live/epg-pin" -> """{}"""
                else -> error("Unexpected request: $key")
            }
        }
        try {
            val settings = f.remote.liveViewSettings()
            assertEquals(LiveViewSettings("raw", null, true, false), settings)

            val updatedSettings = f.remote.updateLiveViewSettings(LiveViewSettings("lineup", "us-combined", true, true))
            assertEquals("lineup", updatedSettings.mode)
            assertEquals("us-combined", updatedSettings.activeLineupId)
            assertTrue(updatedSettings.autoEpgHeal)

            val categories = f.remote.liveCategoryRules()
            assertEquals(2, categories.size)
            assertEquals("Sports", categories[0].displayName)
            assertTrue(categories[1].isAdult)
            assertTrue(categories[1].hidden)

            val updatedCategories = f.remote.updateLiveCategoryRules(
                listOf(LiveCategoryRuleUpdate("xtream:1", "c1", hidden = true, customName = "Sports", sortOrder = 1)),
            )
            assertEquals(true, updatedCategories?.single()?.hidden)

            val lineups = f.remote.liveLineups()
            assertEquals(1, lineups.presets.size)
            assertEquals("US Combined", lineups.presets.single().name)
            assertEquals(477L, lineups.presets.single().channelCount)
            assertEquals(7L, lineups.customCategories.single().id)

            val preview = f.remote.previewLiveLineup("us-combined", "balanced", preserveExisting = true, sourceIds = listOf("xtream:1"))
            assertEquals(342L, preview.matchedChannels)
            assertEquals(1248L, preview.matchedStreams)
            assertEquals("Sports", preview.categories.single().name)
            assertEquals(2, preview.samples.single().streams.size)
            assertEquals("4K", preview.samples.single().streams[1].quality)

            val applied = f.remote.applyLiveLineup("us-combined", "strict", preserveExisting = false)
            assertEquals(342L, applied.matchedChannels)

            val created = f.remote.createLiveCustomCategory("News Mix", sortOrder = 1)
            assertEquals(8L, created.id)
            val patched = f.remote.updateLiveCustomCategory(8L, name = "Top News", sortOrder = 2)
            assertEquals("Top News", patched.name)
            f.remote.setLiveCustomCategoryChannels(7L, listOf(LiveCustomCategoryChannel("xtream:1", "raw-1")))
            f.remote.deleteLiveCustomCategory(8L)

            val started = f.remote.startLiveHealthCheck(sourceIds = listOf("xtream:1"), limit = 100)
            assertTrue(started.running)
            assertEquals(12L, started.checked)
            val finished = f.remote.liveHealthStatus()
            assertTrue(finished.completed)
            assertEquals(92L, finished.alive)
            assertEquals(5L, finished.dead)
            assertEquals(3L, finished.skipped)

            val healed = f.remote.runLiveEpgHeal(apply = true)
            assertEquals(38L, healed.healed)
            assertTrue(healed.applied)
            assertEquals("ESPN.us", healed.samples.single().epgId)

            f.remote.pinLiveEpg("ch1", "ESPN.us")
            assertTrue(calls.contains("PUT /api/iptv/live/epg-pin"))
            assertTrue(bodies.any { it.contains("\"epg_id\":\"ESPN.us\"") })
        } finally {
            f.close()
        }
    }

    @Test fun multiSourceCombinedAndLineupLivePagesPassCleanlyWithoutDifferentSourceError() = runTest {
        val queries = EngineRequests<Parameters>()
        val combinedPage = Json.encodeToString(
            LivePage(
                channels = listOf(
                    wireChannel("a1", "xtream:1", "ESPN", sourceCount = 2, qualityLabel = "FHD"),
                    wireChannel("b2", "xtream:2", "BBC One", sourceCount = 3, qualityLabel = "4K"),
                ),
                groups = emptyList(),
                connections = connections(),
                complete = true,
                availability = Availability.AVAILABLE,
                mode = "combined",
            ),
        )
        val lineupPage = Json.encodeToString(
            LivePage(
                channels = listOf(
                    wireChannel("l1", "lineup", "ESPN", sourceCount = 3, qualityLabel = "4K"),
                    wireChannel("l2", "combined", "TNT", health = "dead"),
                ),
                groups = emptyList(),
                connections = connections(),
                complete = true,
                availability = Availability.AVAILABLE,
                mode = "lineup",
                lineup_id = "us-combined",
            ),
        )
        var modeToReturn = "combined"
        val f = Fixture(this, testScheduler) { request ->
            when {
                request.url.encodedPath.endsWith("/favorites") -> """{"channel_ids":[]}"""
                request.url.encodedPath.endsWith("/guide") ->
                    """{"channel_id":"${request.url.encodedPath.split("/").dropLast(1).last()}","programs":[],"availability":"Unsupported"}"""
                else -> {
                    queries += request.url.parameters
                    if (modeToReturn == "combined") combinedPage else lineupPage
                }
            }
        }
        try {
            f.controller.selectLiveConnection(null)
            advanceUntilIdle()
            assertNull(f.controller.state.value.error, "combined multi-source page must not fail")
            assertNull(f.controller.state.value.liveQuery.connection_id, "combined mode keeps All sources (null)")
            assertEquals(listOf("a1", "b2"), f.controller.state.value.livePage!!.channels.map { it.id })
            assertNull(queries.last()["connection_id"])

            modeToReturn = "lineup"
            f.controller.refreshLive()
            advanceUntilIdle()
            assertNull(f.controller.state.value.error, "lineup mode with mixed connection_ids must not fail")
            assertEquals("lineup", f.controller.state.value.livePage!!.mode)
            assertEquals(listOf("l1", "l2"), f.controller.state.value.livePage!!.channels.map { it.id })
        } finally {
            f.close()
        }
    }

    @Test fun singleSourceRawMismatchStillReportsDifferentTvSourceError() = runTest {
        val mismatchedRawPage = Json.encodeToString(
            LivePage(
                channels = listOf(wireChannel("b2", "xtream:2", "Wrong Source")),
                groups = emptyList(),
                connections = connections(),
                complete = true,
                availability = Availability.AVAILABLE,
                mode = "raw",
            ),
        )
        val f = Fixture(this, testScheduler) { request ->
            when {
                request.url.encodedPath.endsWith("/favorites") -> """{"channel_ids":[]}"""
                else -> mismatchedRawPage
            }
        }
        try {
            f.controller.selectLiveConnection("xtream:1")
            advanceUntilIdle()
            assertContains(f.controller.state.value.error.orEmpty(), "different TV source")
        } finally {
            f.close()
        }
    }

    @Test fun categoryToggleBulkHideRenameAndLineupApplyUpdateStateAndRefreshLive() = runTest {
        val requests = EngineRequests<String>()
        val putBodies = EngineRequests<String>()
        var liveLoads = 0
        var activeMode = "raw"
        var activeLineup: String? = null
        val f = Fixture(this, testScheduler) { request ->
            val key = "${request.method.value} ${request.url.encodedPath}"
            requests += key
            (request.body as? TextContent)?.text?.let { putBodies += it }
            when {
                key == "GET /api/iptv/live/settings" ->
                    """{"mode":"$activeMode","active_lineup_id":${activeLineup?.let { "\"$it\"" } ?: "null"},"combine_sources":false,"auto_epg_heal":false}"""
                key == "PUT /api/iptv/live/settings" -> {
                    val sent = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    activeMode = sent["mode"]?.jsonPrimitive?.content ?: "raw"
                    activeLineup = sent["active_lineup_id"]?.jsonPrimitive?.contentOrNull
                    (request.body as TextContent).text
                }
                key == "GET /api/iptv/live/categories" ->
                    """{"items":[{"source_id":"xtream:1","source_name":"Alpha","category_id":"c1","name":"US Sports","channel_count":50,"is_adult":false,"hidden":false},{"source_id":"xtream:1","source_name":"Alpha","category_id":"c2","name":"FR Movies","channel_count":80,"is_adult":false,"hidden":false},{"source_id":"xtream:2","source_name":"Beta","category_id":"c3","name":"DE News","channel_count":30,"is_adult":false,"hidden":false}]}"""
                key == "PUT /api/iptv/live/categories" -> """{"updated":1}"""
                key == "GET /api/iptv/live/lineups" ->
                    """{"presets":[{"id":"us-combined","name":"US Combined","country":"US","description":"US lineup","channel_count":477,"category_count":14}],"custom_categories":[]}"""
                key == "GET /api/iptv/live/health-check" ->
                    """{"state":"idle","checked":0,"total":0,"alive":0,"dead":0,"skipped":0}"""
                key == "POST /api/iptv/live/lineups/preview" ->
                    """{"lineup_id":"us-combined","matched_channels":300,"total_lineup_channels":477,"matched_streams":900,"categories":[],"samples":[]}"""
                key == "POST /api/iptv/live/lineups/apply" -> {
                    activeMode = "lineup"
                    activeLineup = "us-combined"
                    """{"lineup_id":"us-combined","matched_channels":300,"total_lineup_channels":477,"matched_streams":900,"categories":[],"samples":[]}"""
                }
                request.url.encodedPath.endsWith("/live/channels") -> {
                    liveLoads++
                    Json.encodeToString(
                        LivePage(
                            channels = listOf(wireChannel("ch1", if (activeMode == "lineup") "lineup" else "xtream:1", "ESPN")),
                            groups = emptyList(),
                            connections = connections(),
                            complete = true,
                            availability = Availability.AVAILABLE,
                            mode = activeMode,
                            lineup_id = activeLineup,
                        ),
                    )
                }
                request.url.encodedPath.endsWith("/favorites") -> """{"channel_ids":[]}"""
                request.url.encodedPath.endsWith("/guide") ->
                    """{"channel_id":"ch1","programs":[],"availability":"Unsupported"}"""
                else -> """{}"""
            }
        }
        try {
            f.controller.loadLiveOrganize()
            advanceUntilIdle()
            assertTrue(f.controller.state.value.liveOrganize.loaded)
            assertEquals(3, f.controller.state.value.liveOrganize.categories.size)

            // Single toggle
            f.controller.toggleLiveCategoryHidden("xtream:1", "c1", hidden = true)
            advanceUntilIdle()
            assertTrue(f.controller.state.value.liveOrganize.categories.first { it.categoryId == "c1" }.hidden)
            assertTrue(liveLoads >= 1, "toggling category refreshes Live TV")

            // Bulk hide remaining visible categories
            val visible = f.controller.state.value.liveOrganize.categories.filterNot { it.hidden }
            assertEquals(2, visible.size)
            val loadsBeforeBulk = liveLoads
            f.controller.bulkSetLiveCategoriesHidden(visible, hidden = true)
            advanceUntilIdle()
            assertTrue(f.controller.state.value.liveOrganize.categories.all { it.hidden })
            assertTrue(liveLoads > loadsBeforeBulk, "bulk hide refreshes Live TV")

            // Rename
            f.controller.renameLiveCategory("xtream:1", "c1", "Live Sports")
            advanceUntilIdle()
            assertEquals("Live Sports", f.controller.state.value.liveOrganize.categories.first { it.categoryId == "c1" }.displayName)

            // Preview lineup (does NOT switch mode yet)
            f.controller.previewLiveLineup("us-combined", sensitivity = "balanced", preserveExisting = false)
            advanceUntilIdle()
            assertEquals(300L, f.controller.state.value.liveOrganize.preview?.matchedChannels)
            assertEquals("raw", f.controller.state.value.liveOrganize.settings.mode)

            // Apply lineup (switches mode to lineup & refreshes Live TV)
            val loadsBeforeApply = liveLoads
            f.controller.applyLiveLineup("us-combined", sensitivity = "balanced", preserveExisting = false)
            advanceUntilIdle()
            assertEquals("lineup", f.controller.state.value.liveOrganize.settings.mode)
            assertEquals("us-combined", f.controller.state.value.liveOrganize.settings.activeLineupId)
            assertTrue(liveLoads > loadsBeforeApply, "applying lineup refreshes Live TV immediately")
            assertEquals("lineup", f.controller.state.value.livePage?.mode)

            // Switch back to raw via updateLiveViewSettings
            f.controller.updateLiveViewSettings(mode = "raw", activeLineupId = "us-combined", combineSources = true, autoEpgHeal = true)
            advanceUntilIdle()
            assertEquals("raw", f.controller.state.value.liveOrganize.settings.mode)
            assertTrue(f.controller.state.value.liveOrganize.settings.combineSources)
            assertTrue(f.controller.state.value.liveOrganize.settings.autoEpgHeal)
            assertNull(f.controller.state.value.liveQuery.connection_id, "combineSources clears pinned connection_id")
        } finally {
            f.close()
        }
    }

    @Test fun aCategoryFormClosesOnTheAnswerAndKeepsTheReasonOfARefusal() = runTest {
        var refused = true
        val writes = EngineRequests<String>()
        val f = Fixture(this, testScheduler) { request ->
            val key = "${request.method.value} ${request.url.encodedPath}"
            if (request.method != HttpMethod.Get) {
                writes += key
                if (refused) error("refused")
            }
            when (key) {
                "POST /api/iptv/live/custom-categories" -> """{"id":8,"name":"News Mix","sort_order":0,"channel_count":0}"""
                "PUT /api/iptv/live/categories" ->
                    """{"items":[{"source_id":"xtream:1","source_name":"Alpha","category_id":"c1","name":"US Sports","custom_name":"Live Sports","channel_count":115,"is_adult":false,"hidden":false,"sort_order":1}]}"""
                else -> error("no reload")
            }
        }
        try {
            var closed = 0
            val rename = liveCategoryRenameTarget("xtream:1", "c1")
            val save = {
                f.controller.createLiveCustomCategory("News Mix") { closed++ }
                f.controller.renameLiveCategory("xtream:1", "c1", "Live Sports") { closed++ }
            }
            save()
            assertTrue(f.controller.state.value.mutations.isPending(liveCategoryCreateTarget), "the form is pending in the frame of the press")
            assertTrue(f.controller.state.value.mutations.isPending(rename), "the form is pending in the frame of the press")
            advanceUntilIdle()
            assertEquals(0, closed, "a refused form stays open")
            assertNotNull(f.controller.state.value.mutations.failure(liveCategoryCreateTarget))
            assertNotNull(f.controller.state.value.mutations.failure(rename))
            assertNull(f.controller.state.value.liveOrganize.error, "the form shows the reason, so the page does not repeat it")
            refused = false
            save()
            advanceUntilIdle()
            assertEquals(2, closed, "each saved form closes once, also when the reload after it fails")
            assertNull(f.controller.state.value.mutations.failure(liveCategoryCreateTarget))
            assertNull(f.controller.state.value.mutations.failure(rename))
            assertEquals(4, writes.size)
        } finally {
            f.close()
        }
    }

    @Test fun unknownSettingsDefaultToTheBackendDefaults() {
        assertEquals(LiveViewSettings(mode = "raw", activeLineupId = null, combineSources = true, autoEpgHeal = true), LiveOrganizeState().settings)
    }

    private inner class SettingsBackend(val settingsAvailable: suspend () -> Unit = {}) {
        var stored = buildJsonObject {
            put("mode", "raw")
            put("active_lineup_id", JsonNull)
            put("combine_sources", true)
            put("auto_epg_heal", false)
        }
        val putBodies = EngineRequests<JsonObject>()

        fun fixture(scope: CoroutineScope, scheduler: TestCoroutineScheduler) = Fixture(scope, scheduler) { request ->
            val key = "${request.method.value} ${request.url.encodedPath}"
            when {
                key == "GET /api/iptv/live/settings" -> { val snapshot = stored; settingsAvailable(); snapshot.toString() }
                key == "PUT /api/iptv/live/settings" -> {
                    val sent = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    putBodies += sent
                    stored = JsonObject(stored + sent)
                    stored.toString()
                }
                key == "GET /api/iptv/live/categories" -> """{"items":[]}"""
                key == "GET /api/iptv/live/lineups" -> """{"presets":[],"custom_categories":[]}"""
                key == "GET /api/iptv/live/health-check" -> """{"state":"idle"}"""
                request.url.encodedPath.endsWith("/live/channels") -> Json.encodeToString(
                    LivePage(
                        channels = listOf(wireChannel("ch1", "xtream:1", "ESPN")),
                        groups = emptyList(),
                        connections = connections(),
                        complete = true,
                        availability = Availability.AVAILABLE,
                    ),
                )
                request.url.encodedPath.endsWith("/favorites") -> """{"channel_ids":[]}"""
                request.url.encodedPath.endsWith("/guide") -> """{"channel_id":"ch1","programs":[],"availability":"Unsupported"}"""
                else -> """{}"""
            }
        }
    }

    @Test fun settingChangeDuringSlowOrganizeLoadLeavesOtherSettingsUntouched() = runTest {
        val gate = CompletableDeferred<Unit>()
        val backend = SettingsBackend(settingsAvailable = { gate.await() })
        val f = backend.fixture(this, testScheduler)
        try {
            f.controller.loadLiveOrganize()
            runCurrent()
            assertFalse(f.controller.state.value.liveOrganize.loaded)

            f.controller.updateLiveViewSettings(f.controller.state.value.liveOrganize.settings.copy(mode = "combined"))
            runCurrent()
            assertEquals(listOf(buildJsonObject { put("mode", "combined") }), backend.putBodies.toList())
            assertEquals("combined", f.controller.state.value.liveOrganize.settings.mode)

            gate.complete(Unit)
            advanceUntilIdle()
            assertTrue(f.controller.state.value.liveOrganize.loaded)
            val expected = LiveViewSettings(mode = "combined", activeLineupId = null, combineSources = true, autoEpgHeal = false)
            assertEquals(expected, f.controller.state.value.liveOrganize.settings)
        } finally {
            f.close()
        }
    }

    @Test fun settingChangeAfterFailedOrganizeLoadLeavesOtherSettingsUntouched() = runTest {
        val backend = SettingsBackend(settingsAvailable = { error("settings unavailable") })
        val f = backend.fixture(this, testScheduler)
        try {
            f.controller.loadLiveOrganize()
            advanceUntilIdle()
            assertFalse(f.controller.state.value.liveOrganize.loaded)
            assertNotNull(f.controller.state.value.liveOrganize.error)

            val current = f.controller.state.value.liveOrganize.settings
            f.controller.updateLiveViewSettings(current.copy(combineSources = !current.combineSources))
            advanceUntilIdle()
            f.controller.updateLiveViewSettings(mode = "lineup")
            advanceUntilIdle()

            assertEquals(
                listOf(buildJsonObject { put("combine_sources", false) }, buildJsonObject { put("mode", "lineup") }),
                backend.putBodies.toList(),
            )
            val expected = LiveViewSettings(mode = "lineup", activeLineupId = null, combineSources = false, autoEpgHeal = false)
            assertEquals(expected, f.controller.state.value.liveOrganize.settings)
            assertEquals(JsonPrimitive(false), backend.stored["auto_epg_heal"])
        } finally {
            f.close()
        }
    }

    @Test fun liveScreenDisplaysAllSourcesOptionOrganizeChipModeSubtitleAndChannelBadges() {
        val pickedSources = mutableListOf<String?>()
        var openedOrganize = 0
        val channels = listOf(
            LiveChannel(
                Card(MediaIdentity("ch1", "live", emptyList()), provider_id = "lineup", title = "ESPN", badges = emptyList()),
                number = "206",
                id = "ch1",
                connectionId = "lineup",
                sourceCount = 3,
                qualityLabel = "4K",
            ),
            LiveChannel(
                Card(MediaIdentity("ch2", "live", emptyList()), provider_id = "lineup", title = "Backup Feed", badges = emptyList()),
                number = "207",
                id = "ch2",
                connectionId = "lineup",
                health = "dead",
            ),
        )
        val scene = ImageComposeScene(1280, 800, Density(1f)) {
            ViptvTheme(false) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    LiveScreen(
                        channels = channels,
                        television = false,
                        start = null,
                        now = null,
                        watch = {},
                        sources = mapOf("xtream:1" to "Alpha IPTV", "xtream:2" to "Beta IPTV"),
                        selectedSource = null,
                        sourceChanged = { pickedSources += it },
                        organize = { openedOrganize++ },
                        modeSummary = LiveModeSummary(mode = "lineup", lineupLabel = "US Combined"),
                    )
                }
            }
        }
        try {
            frames(scene)
            val texts = nodes(scene).map(::text)
            assertTrue(texts.any { it == "Source: All sources" }, "multi-source selector defaults to All sources: $texts")
            assertTrue(texts.any { it == "US Combined" }, "lineup mode badge renders in header: $texts")
            assertTrue(texts.any { it == "4K" }, "quality badge renders: $texts")
            assertTrue(texts.any { it == "3 sources" }, "multi-source badge renders: $texts")
            assertTrue(texts.any { it.contains("Offline") }, "dead stream badge renders: $texts")

            // Open Source dropdown and select a single provider
            val sourceChip = nodes(scene).single { it.config.getOrNull(SemanticsProperties.Role) == Role.DropdownList && text(it) == "Source: All sources" }
            assertTrue(sourceChip.config[SemanticsActions.OnClick].action!!.invoke())
            frames(scene)
            val betaRow = nodes(scene).single { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton && text(it).startsWith("Beta IPTV") }
            assertTrue(betaRow.config[SemanticsActions.OnClick].action!!.invoke())
            frames(scene)
            assertEquals(listOf<String?>("xtream:2"), pickedSources)

            // Click Organize button
            val organizeBtn = nodes(scene).first { it.config.contains(SemanticsActions.OnClick) && text(it) == "Organize" }
            assertTrue(organizeBtn.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(1, openedOrganize)
        } finally {
            scene.close()
        }
    }

    @Test fun liveOrganizeScreenRendersCategoriesLineupAndToolsTabsOnDesktopAndTv() {
        val sampleState = LiveOrganizeState(
            settings = LiveViewSettings(mode = "raw", activeLineupId = "us-combined", combineSources = true, autoEpgHeal = false),
            categories = listOf(
                LiveCategoryRuleItem("xtream:1", "Alpha IPTV", "c1", "US Sports", channelCount = 115, isAdult = false, hidden = false),
                LiveCategoryRuleItem("xtream:2", "Beta IPTV", "c2", "Adult 18+", channelCount = 24, isAdult = true, hidden = true),
            ),
            presets = listOf(
                LiveLineupPreset("us-combined", "US Combined", "US", "Major US networks", channelCount = 477, categoryCount = 14),
            ),
            preview = LiveLineupPreview(
                lineupId = "us-combined",
                matchedChannels = 342,
                totalLineupChannels = 477,
                matchedStreams = 1248,
                categories = listOf(LiveLineupCategoryMatch("Sports", 44, 50)),
                samples = listOf(
                    LiveLineupSample(
                        206, "ESPN", "Sports",
                        listOf(LiveLineupSampleStream("xtream:1", "US| ESPN FHD", "exact", 100, "FHD")),
                    ),
                ),
            ),
            healthStatus = LiveHealthStatus("completed", checked = 100, total = 100, alive = 92, dead = 5, skipped = 3),
            epgHealResult = LiveEpgHealResult(scanned = 320, missingBefore = 45, healed = 38, remainingMissing = 7),
            loaded = true,
        )

        var appliedLineup: String? = null
        val desktopScene = ImageComposeScene(1280, 1600, Density(1f)) {
            ViptvTheme(false) {
                LiveOrganizeScreen(
                    state = sampleState,
                    onClose = {},
                    onRefresh = {},
                    onUpdateSettings = {},
                    onToggleCategory = { _, _, _ -> },
                    onBulkSetHidden = { _, _ -> },
                    onRenameCategory = { _, _, _, _ -> },
                    onPreviewLineup = { _, _, _ -> },
                    onApplyLineup = { id, _, _ -> appliedLineup = id },
                    onCreateCustomCategory = { _, _ -> },
                    onDeleteCustomCategory = {},
                    onStartHealthCheck = {},
                    onRefreshHealthCheck = {},
                    onPollHealthCheck = {},
                    onRunEpgHeal = {},
                    onPinEpg = { _, _ -> },
                )
            }
        }
        try {
            frames(desktopScene)
            val catTexts = nodes(desktopScene).map(::text)
            assertTrue(catTexts.any { it == "Live TV Organizer" })
            assertTrue(catTexts.any { it == "US Sports" })
            assertTrue(catTexts.any { it == "Hide matching" })

            // Switch to Rebuild Lineup tab
            val lineupTab = nodes(desktopScene).single { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && text(it) == "Rebuild Lineup" }
            assertTrue(lineupTab.config[SemanticsActions.OnClick].action!!.invoke())
            frames(desktopScene)
            val lineupTexts = nodes(desktopScene).map(::text)
            assertTrue(lineupTexts.any { it.contains("US Combined") }, "lineup preset renders: $lineupTexts")
            assertTrue(lineupTexts.any { it.contains("342 / 477 channels") }, "preview stats render: $lineupTexts")
            val applyBtn = nodes(desktopScene).first { it.config.contains(SemanticsActions.OnClick) && text(it).contains("Apply & Rebuild Lineup") }
            assertTrue(applyBtn.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals("us-combined", appliedLineup)

            // Switch to Health & EPG tab
            val toolsTab = nodes(desktopScene).single { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && text(it) == "Health & EPG" }
            assertTrue(toolsTab.config[SemanticsActions.OnClick].action!!.invoke())
            frames(desktopScene)
            val toolTexts = nodes(desktopScene).map(::text)
            assertTrue(toolTexts.any { it == "Stream Health Check" })
            assertTrue(toolTexts.any { it == "EPG Auto-Match & Heal" })
            assertTrue(toolTexts.any { it.contains("never marked dead") })
        } finally {
            desktopScene.close()
        }

        // Verify TV Organizer renders cleanly too
        val tvScene = ImageComposeScene(1920, 1080, Density(1f)) {
            ViptvTheme(true) {
                TvLiveOrganizeScreen(
                    state = sampleState,
                    onClose = {},
                    onRefresh = {},
                    onUpdateSettings = {},
                    onToggleCategory = { _, _, _ -> },
                    onBulkSetHidden = { _, _ -> },
                    onPreviewLineup = { _, _, _ -> },
                    onApplyLineup = { _, _, _ -> },
                    onStartHealthCheck = {},
                    onRefreshHealthCheck = {},
                    onPollHealthCheck = {},
                    onRunEpgHeal = {},
                )
            }
        }
        try {
            frames(tvScene)
            val tvTexts = nodes(tvScene).map(::text)
            assertTrue(tvTexts.any { it == "Live TV Organizer" })
            assertTrue(tvTexts.any { it.contains("Raw categories") }, "TV mode tiles render: $tvTexts")
            assertTrue(tvTexts.any { it.contains("Apply & Rebuild Lineup") }, "TV lineup action renders: $tvTexts")
        } finally {
            tvScene.close()
        }
    }

    @Test fun liveRouteShowsOrganizeOnlyForAuthorizedServerUsersAndHidesInLocalMode() {
        val page = LivePage(
            channels = listOf(wireChannel("ch1", "xtream:1", "ESPN")),
            groups = emptyList(),
            connections = connections(),
            complete = true,
            availability = Availability.AVAILABLE,
        )
        for ((label, localMode, access, expectedOrganize) in listOf(
            Quad("server owner", false, AccountAccess("owner", true), true),
            Quad("server member", false, AccountAccess("member", true), false),
            Quad("local mode", true, AccountAccess("owner", true), false),
        )) {
            val scope = CoroutineScope(Dispatchers.Unconfined)
            val controller = ApplicationController(scope, store).also {
                it.mutable.value = ApplicationState(
                    screen = Screen.Live,
                    selectedProfile = "1",
                    localMode = localMode,
                    accountAccess = access,
                    livePage = page,
                )
            }
            val scene = ImageComposeScene(1280, 800, Density(1f)) {
                ViptvTheme(false) {
                    Surface(Modifier.fillMaxSize(), color = Palette.background) {
                        ConfigureImageLoading()
                        val state by controller.state.collectAsState()
                        LiveRoute(state, controller, false)
                    }
                }
            }
            try {
                frames(scene)
                val hasOrganize = nodes(scene).any { text(it) == "Organize" }
                assertEquals(expectedOrganize, hasOrganize, "$label: Organize visibility mismatch")
            } finally {
                scene.close()
                scope.cancel()
            }
        }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private fun frames(scene: ImageComposeScene) = repeat(20) { scene.render(it * 16_666_667L).close() }
    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
}
