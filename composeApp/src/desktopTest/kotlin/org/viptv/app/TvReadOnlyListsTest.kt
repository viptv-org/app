package org.viptv.app

import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.toSize
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.guardrails.TestTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class TvReadOnlyListsTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private class Page(val name: String, val section: String, val rows: List<String>, val viewers: List<SettingsViewer> = readOnly,
        val open: SettingsReadsPage.() -> Unit = {}, val serve: SettingsReadsServer.() -> Unit)

    private class Walk(val page: Page, val viewer: SettingsViewer) {
        override fun toString() = "${page.name} ${viewer.name.lowercase()}"
    }

    private val titles = named("Harbour film", 14)
    private val connections = named("Harbour account", 8)
    private val playlists = named("Lantern playlist", 6)
    private val devices = named("Meadow tablet", 12)

    private val walks = listOf(
        Page("matches", "VOD matches", titles, SettingsViewer.entries) { answers[VOD_MATCHES] = matches(titles) },
        Page("sources", "Source integrations", connections + playlists) {
            connections = this@TvReadOnlyListsTest.connections
            sources = playlists
        },
        Page("sources without an account", "Source integrations", playlists) {
            connections = emptyList()
            sources = playlists
        },
        Page("sources the server lacks", "Source integrations", playlists, SettingsViewer.entries) { answers[SOURCES] = lacking(playlists) },
        Page("connection", "Source integrations",
            listOf("Sync now", "Check info", "Edit name and content", "Replace password", "Remove connection", "Back"), SettingsViewer.entries,
            open = {
                activate("Harbor TV")
                until("the connection") { shows("Sync now") }
            }) { },
        Page("add-ons", "Add-ons", named("Willow add-on", 14)) { addons = named("Willow add-on", 14) },
        Page("gateways", "Playback gateways", named("Orchard relay", 8)) { gateways = named("Orchard relay", 8) },
        Page("devices", "Account", devices, open = { activate("Devices & sessions") }) { answers[DEVICES] = signedIn(devices) },
    ).flatMap { page -> page.viewers.map { Walk(page, it) } }

    @Test @Each("walks") fun theRemoteReachesEveryRow(walk: Walk) {
        val list = walk.page
        SettingsReadsPage(Surfaces.tv, images, list.section, SettingsReadsServer().signedInAs(walk.viewer).apply(list.serve)).use { page -> with(page) {
            knowsTheViewer()
            list.open(this)
            until("the rows") { shows(list.rows.first()) }
            frames(30)
            if (focused() == listOf(list.section)) move(Key.DirectionRight, FocusDirection.Right)
            val path = mutableListOf(focused().joinToString())
            while (path.size < 4 || path.takeLast(4).distinct().size > 1) {
                move(Key.DirectionDown, FocusDirection.Down)
                frames(8)
                path += focused().joinToString()
                check(path.size < 60) { "Down never ends: $path" }
            }
            capture("walked-${walk.toString().replace(' ', '-')}")
            assertEquals(emptyList(), list.rows.filter { row -> path.none { row in it } }, "$walk: rows the remote never reached; it went $path")
            val last = nodes().single { it.config.getOrNull(SemanticsProperties.Focused) == true }
            assertEquals(Rect(last.positionInRoot, last.size.toSize()), last.boundsInRoot, "$walk: the last row is cut off")
        } }
    }

    private val readers = readOnly

    @Test @Each("readers") fun aTitleThatCannotBeMatchedDoesNothingOnPress(viewer: SettingsViewer) {
        SettingsReadsPage(Surfaces.tv, images, "VOD matches", SettingsReadsServer().signedInAs(viewer)).use { page -> with(page) {
            knowsTheViewer()
            until("the titles") { shows("Paper Tides") }
            frames(30)
            move(Key.DirectionDown, FocusDirection.Down)
            assertTrue("Paper Tides" in focused().single(), "the remote is on ${focused()}")
            assertTrue(nodes().single { it.config.getOrNull(SemanticsProperties.Focused) == true }.config.contains(SemanticsProperties.Disabled))
            key(Key.Enter)
            frames(20)
            assertNull(state.vodMatches?.form, "a match form opened that cannot be saved")
            assertTrue("Paper Tides" in focused().single(), "the press moved the remote to ${focused()}")
            assertEquals(emptyList(), server.asked.snapshot().filterNot { it.startsWith("GET ") }, "a press asked the server for a change")
        } }
    }

    @Test fun loadingMoreTitlesKeepsTheRemoteInTheList() {
        val server = SettingsReadsServer().signedInAs(SettingsViewer.Member).apply { answers[VOD_MATCHES] = matches(titles.take(8), next = "8") }
        SettingsReadsPage(Surfaces.tv, images, "VOD matches", server).use { page -> with(page) {
            knowsTheViewer()
            until("the titles") { shows(titles.first()) }
            frames(30)
            repeat(8) { move(Key.DirectionDown, FocusDirection.Down); frames(8) }
            assertEquals(listOf("Load more titles"), focused())
            server.hold(VOD_MATCHES)
            server.answers[VOD_MATCHES] = matches(titles.drop(8))
            key(Key.Enter)
            frames(20)
            assertEquals(listOf("Load more titles"), focused(), "the press took the remote off the row while it loads")
            server.release(VOD_MATCHES)
            until("the next titles") { state.vodMatches?.rows?.size == titles.size }
            frames(40)
            capture("more-titles")
            assertTrue(titles[8] in focused().singleOrNull().orEmpty(), "after the answer the remote is on ${focused()}")
        } }
    }

    private companion object {
        val readOnly = listOf(SettingsViewer.Member, SettingsViewer.Locked)

        fun named(name: String, count: Int) = (1..count).map { "$name ${it.toString().padStart(2, '0')}" }

        fun matches(names: List<String>, next: String? = null) =
            names.joinToString(",", """{"items":[""", """],"next_cursor":${next?.let { "\"$it\"" }}}""") {
                """{"vod_id":"vod:$it","provider_id":1,"type":"movie","name":"$it","year":2016}""" }

        fun lacking(names: List<String>) = names.withIndex().joinToString(",", """{"revision":1,"connections":[],"schemas":[""", "]}") { (index, name) ->
            """{"plugin_id":"source$index","name":"$name","state":"Unavailable","runtime_enabled":false,"connection_id":null}""" }

        fun signedIn(names: List<String>) = names.withIndex().joinToString(",",
            """{"account":{"id":"1","username":"sam","name":"Sam","role":"member"},"devices":[""", """],"can_sign_out_all":false}""") { (index, name) ->
            """{"id":"d$index","name":"$name","kind":"device","created_at":1791982800,"current":${index == 0},"can_sign_out":false,"can_rename":false}""" }
    }
}
