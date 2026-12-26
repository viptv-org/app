@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.Button
import org.viptv.app.components.DangerConfirmButton
import org.viptv.app.components.TextButton
import org.viptv.app.components.dangerButtonColors
import org.viptv.app.connection.ApprovedTitle
import org.viptv.app.connection.LiveCustomCategory
import org.viptv.app.connection.ParentTitlesState
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ServerProfile
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamRefresh
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.features.downloads.PillButton
import org.viptv.app.features.entry.ProfileEditScreen
import org.viptv.app.features.live.LiveOrganizeScreen
import org.viptv.app.features.settings.ParentTitlesSettings
import org.viptv.app.features.settings.ProfileRow
import org.viptv.app.features.settings.TvDialogAction
import org.viptv.app.features.settings.XtreamConnectionsSettings
import org.viptv.app.features.settings.rememberTvDialogStop
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.LiveOrganizeState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class DangerInkTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    internal enum class Look { On, Off, Running }

    internal class DangerUser(val name: String, val label: String, val surface: TestSurface, val runs: Boolean = false,
        val content: @Composable (Look) -> Unit) {
        override fun toString() = name
    }

    private val layouts = settingsLayouts

    private val users = listOf(
        DangerUser("a confirm button", "Remove", Surfaces.phone, runs = true) { look ->
            Centered { DangerConfirmButton("Remove", {}, enabled = look != Look.Off, pending = look == Look.Running) }
        },
        DangerUser("a filled button", "Delete account", Surfaces.desktop1280, runs = true) { look ->
            Centered { Button({}, enabled = look == Look.On, colors = dangerButtonColors(look == Look.Running, filled = true)) { Text("Delete account") } }
        },
        DangerUser("a download", "Delete", Surfaces.phone) { look ->
            Centered { PillButton("Delete", {}, danger = true, enabled = look == Look.On) }
        },
        DangerUser("a profile row", "Delete profile", Surfaces.phone) { look ->
            Centered { ProfileRow("Delete profile", danger = true, enabled = look == Look.On) {} }
        },
        DangerUser("a custom live category", "Delete Harbour mix", Surfaces.tablet) { look ->
            LiveOrganizeScreen(LiveOrganizeState(customCategories = listOf(LiveCustomCategory(7, "Harbour mix")), loaded = true, busy = look == Look.Off),
                {}, {}, {}, { _, _, _ -> }, { _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _, _ -> }, { _, _ -> }, {}, {}, {}, {}, {}, { _, _ -> })
        },
        DangerUser("an edited profile", "Delete profile", Surfaces.desktop1280) { look ->
            ProfileEditScreen(Profile("2", "Harbor Kid", null), 3, look == Look.Off, null, compact = false, back = {}, rename = { _, _ -> },
                setPin = { _, _ -> }, setAvatar = { _, _, _ -> }, delete = {}, pinAvailable = false)
        },
        DangerUser("an approved title", "Remove approval", Surfaces.tablet) { look ->
            ParentTitlesSettings(ParentTitlesState("2", "Child", loaded = true, approved = listOf(ApprovedTitle("tt1", "movie", "Example film"))),
                look == Look.Off, null, {}, {}, {}, { _, _ -> }, {})
        },
        DangerUser("an Xtream connection", "Remove", Surfaces.tablet) { look ->
            XtreamConnectionsSettings(listOf(XtreamConnection(1, "Living room", XtreamScopes(), true, XtreamRefresh("succeeded", null))), null,
                look == Look.Off, null, null, true, null, compact = false, back = {}, request = {}, create = { _, _, _, _, _, _ -> },
                update = { _, _, _, _ -> }, replacePassword = { _, _, _ -> }, sync = {}, setDefault = {}, remove = {})
        },
        DangerUser("a TV action", "Remove", Surfaces.tv, runs = true) { look ->
            Centered { TvDialogAction(1f, "Remove", enabled = look == Look.On, danger = true, pending = look == Look.Running) {} }
        },
        DangerUser("a TV action under the remote", "Remove", Surfaces.tv, runs = true) { look ->
            val stop = rememberTvDialogStop()
            Centered { TvDialogAction(1f, "Remove", stop, enabled = look == Look.On, danger = true, pending = look == Look.Running) {} }
            LaunchedEffect(Unit) { stop.requester.requestFocus() }
        },
    )

    @Composable private fun Centered(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }

    @Test @Each("users") fun theDangerInkMeansThatAPressWorks(user: DangerUser) {
        for (look in Look.entries.filter { it != Look.Running || user.runs }) {
            val scene = user.surface.scene(images, heightDp = if (user.surface.television) user.surface.heightDp else 1600) { user.surface.Themed { user.content(look) } }
            try {
                val end = scene.renderFrames(count = 30)
                val button = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                    .first { it.config.contains(SemanticsActions.OnClick) && user.label in words(it) }
                assertEquals(look != Look.On, button.config.contains(SemanticsProperties.Disabled), "${user.name}, $look")
                val red = redness(scene, end, button)
                when (look) {
                    Look.Off -> assertTrue(red < OFF, "${user.name} keeps the danger ink while it is off ($red)")
                    Look.On -> assertTrue(red > ON, "${user.name}: no danger ink ($red)")
                    Look.Running -> assertTrue(red > DIMMED, "${user.name} loses the danger ink while it runs ($red)")
                }
            } finally { scene.close() }
        }
    }

    @Test fun aSwitchedOffDangerButtonIsDimmedLikeItsNeighbours() {
        val scene = Surfaces.phone.scene(images) {
            Surfaces.phone.Themed {
                Centered { Row {
                    TextButton({}, enabled = false) { Text("Replace") }
                    TextButton({}, enabled = false, colors = dangerButtonColors()) { Text("Delete") }
                    DangerConfirmButton("Remove", {}, enabled = false)
                } }
            }
        }
        try {
            scene.renderFrames(count = 10)
            val inks = scene.everyNode().filter { it.config.contains(SemanticsProperties.Text) }.associate { words(it).first() to ink(it) }
            assertEquals(setOf("Replace", "Delete", "Remove"), inks.keys)
            assertEquals(1, inks.values.toSet().size, "one of these looks more usable than the others: $inks")
        } finally { scene.close() }
    }

    @Test @Each("layouts") fun noSwitchedOffSettingsButtonKeepsTheDangerInk(surface: TestSurface) {
        val tall = if (surface.television) surface else TestSurface("${surface.name}-tall", surface.widthDp, 2400, 1f, surface.formFactor, browser = surface.browser)
        val household = kidsHousehold.copy(profiles = listOf(ServerProfile("1", "Sam"), ServerProfile("2", "Ada")))
        val server = SettingsReadsServer().apply { answers += PASSKEYS to passkeys; addonCapabilities = listOf("Discovery", "Sources") }
        val pages = settingsPages(tall, SettingsPageKind.Reads)
        val red = mutableSetOf<String>()
        SettingsReadsPage(tall, images, pages.first(), server).use { page ->
            page.controller.mutable.value = page.state.copy(profiles = listOf(Profile("1", "Sam", null), Profile("2", "Ada", null)),
                profileManagement = household, parentSettings = household)
            reportSettingsProblems(pages.flatMap { name ->
                if (name != pages.first()) page.open(name)
                page.settled()
                red += page.dangerButtons(off = false)
                page.controller.mutable.value = page.state.copy(busy = true)
                page.frames(20)
                val kept = page.dangerButtons(off = true)
                page.controller.mutable.value = page.state.copy(busy = false)
                page.frames(4)
                kept.map { "$name: $it keeps the danger ink while it is off" }
            })
        }
        val expected = if (surface.television) setOf("Remove", "Delete profile")
            else setOf("Remove", "Remove PIN", "Delete", "Delete profile", "Sign out of all devices")
        assertTrue(red.containsAll(expected), "$surface: only $red had the danger ink to lose")
    }

    private fun SettingsReadsPage.dangerButtons(off: Boolean) = everyNode()
        .filter { it.config.contains(SemanticsActions.OnClick) && it.config.contains(SemanticsProperties.Disabled) == off }
        .filter { button -> below(button).any { node -> ink(node)?.let(::isDanger) == true } }
        .map { button -> below(button).map(::label).filter(String::isNotBlank).distinct().joinToString(" ") }

    private fun below(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::below)

    private fun words(node: SemanticsNode) = below(node).flatMap { below ->
        below.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + below.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    }

    private fun ink(node: SemanticsNode): Color? {
        val results = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        return results.singleOrNull()?.layoutInput?.style?.color
    }

    private fun isDanger(color: Color) = color.red - maxOf(color.green, color.blue) > ON

    private fun redness(scene: ImageComposeScene, frame: Long, node: SemanticsNode): Float {
        val bounds = node.boundsInRoot
        val bitmap = scene.render(frame * FRAME_NANOS).use { Bitmap.makeFromImage(it) }
        return bitmap.use {
            (bounds.top.toInt() until bounds.bottom.toInt()).maxOf { y ->
                (bounds.left.toInt() until bounds.right.toInt()).maxOf { x ->
                    Color(it.getColor(x, y)).run { red - maxOf(green, blue) }
                }
            }
        }
    }

    private companion object {
        const val ON = .3f
        const val DIMMED = .16f
        const val OFF = .08f
        const val PASSKEYS = "/api/auth/passkeys"
        const val passkeys = """{"passkeys":[{"id":"k1","name":"Laptop","transports":[],"backed_up":true,"created_at":100,"last_used_at":null}],"password_login":true,"max_passkeys":20}"""
    }
}
