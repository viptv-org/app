package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.viptv.app.connection.Profile
import org.viptv.app.features.downloads.LocalDownloadActions
import org.viptv.app.features.settings.SettingsGroup
import org.viptv.app.features.settings.SettingsRow
import org.viptv.app.features.settings.SettingsScreen
import org.viptv.app.features.settings.TvSettingsPreferences
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class SettingsGroupsLayoutTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private enum class Kind { Phone, Tablet, Desktop, Web, Tv }

    private data class Layout(val kind: Kind, val width: Int, val devices: Boolean, val stremio: Boolean, val downloads: Boolean,
        val rows: List<Pair<SettingsGroup, List<String>>>)

    // The rail and the list compose only what fits, so the scene is taller than any layout's rows.
    private val sceneHeight = 4000

    private val profileRows = listOf("Profile", "Parental controls", "Import from Stremio")
    private val playbackRows = listOf("Playback", "Subtitles & audio")
    private val aboutHelpRows = listOf("About", "Help")

    private val layouts = listOf(
        Layout(Kind.Phone, 390, devices = true, stremio = true, downloads = true, rows = listOf(
            SettingsGroup.Profile to profileRows,
            SettingsGroup.Playback to playbackRows,
            SettingsGroup.Account to listOf("Account & security", "Household PIN", "Devices & sessions", "Add a device", "Add-ons", "Source integrations", "VOD matches", "Change server", "Sign out", "Delete account"),
            SettingsGroup.ThisDevice to listOf("Display", "Downloads"),
            SettingsGroup.AboutHelp to aboutHelpRows)),
        Layout(Kind.Tablet, 1000, devices = false, stremio = true, downloads = true, rows = listOf(
            SettingsGroup.Profile to profileRows,
            SettingsGroup.Playback to playbackRows,
            SettingsGroup.Account to listOf("Account & security", "Household PIN", "Add a device", "Add-ons", "Source integrations", "VOD matches", "Change server", "Sign out", "Delete account"),
            SettingsGroup.ThisDevice to listOf("Display", "Downloads"),
            SettingsGroup.AboutHelp to aboutHelpRows)),
        Layout(Kind.Desktop, 1440, devices = false, stremio = false, downloads = false, rows = listOf(
            SettingsGroup.Profile to listOf("Profile", "Parental controls"),
            SettingsGroup.Playback to playbackRows,
            SettingsGroup.Account to listOf("Account & security", "Household PIN", "Add a device", "Add-ons", "Source integrations", "VOD matches", "Change server", "Sign out", "Delete account"),
            SettingsGroup.ThisDevice to listOf("Display"),
            SettingsGroup.AboutHelp to aboutHelpRows)),
        Layout(Kind.Web, 1440, devices = true, stremio = true, downloads = false, rows = listOf(
            SettingsGroup.Profile to profileRows,
            SettingsGroup.Playback to playbackRows,
            SettingsGroup.Account to listOf("Account & security", "Household PIN", "Devices & sessions", "Add a device", "Add-ons", "Source integrations", "VOD matches", "Sign out", "Delete account"),
            SettingsGroup.ThisDevice to listOf("Display"),
            SettingsGroup.AboutHelp to aboutHelpRows)),
        Layout(Kind.Tv, 1920, devices = false, stremio = false, downloads = false, rows = listOf(
            SettingsGroup.Profile to listOf("Profile", "Switch profile", "Parental controls"),
            SettingsGroup.Playback to playbackRows,
            SettingsGroup.Account to listOf("Account", "Add-ons", "Source integrations", "VOD matches", "Playback gateways", "Change server", "Sign out"),
            SettingsGroup.ThisDevice to listOf("Display"),
            SettingsGroup.AboutHelp to listOf("About"))),
    )

    private val knownLabels = (SettingsRow.entries.map { it.label } + TvSettingsSection.entries.map { it.label }).distinct()

    @Test fun theGroupsFollowProfilePlaybackAccountThisDeviceAboutAndHelp() {
        assertEquals(listOf("Profile", "Playback", "Account", "This device", "About & Help"), SettingsGroup.entries.map { it.label })
    }

    @Test fun everyLayoutShowsItsGroupsInOrderWithItsOwnRowsAndEndsWithAboutAndHelp() {
        for (layout in layouts) {
            val scene = scene(layout)
            try {
                val nodes = render(scene)
                val name = layout.kind.name
                val inList = { node: SemanticsNode -> layout.kind != Kind.Tv || node.boundsInRoot.left < 560f }
                val heading = nodes.filter { it.config.getOrNull(SemanticsProperties.Heading) != null && inList(it) }
                    .sortedBy { it.boundsInRoot.top }
                val groups = layout.rows.map { it.first }
                assertEquals(groups.map { it.label.uppercase() }, heading.map(::text).filter { label -> SettingsGroup.entries.any { it.label.uppercase() == label } },
                    "$name: labelled groups in spec order, with no label over an empty group")
                assertEquals(SettingsGroup.entries.filter { it in groups }, groups, "$name: expected groups keep the spec order")
                val groupTop = heading.associate { text(it) to it.boundsInRoot.top }
                val clickable = nodes.filter { it.config.contains(SemanticsActions.OnClick) && inList(it) }
                for ((index, entry) in layout.rows.withIndex()) {
                    val (group, rows) = entry
                    val start = requireNotNull(groupTop[group.label.uppercase()])
                    val end = layout.rows.getOrNull(index + 1)?.let { groupTop[it.first.label.uppercase()] } ?: Float.MAX_VALUE
                    val held = clickable.filter { it.boundsInRoot.top in start..end }.sortedBy { it.boundsInRoot.top }.mapNotNull(::rowOf)
                    assertEquals(rows, held, "$name: the ${group.label} group holds its rows in order")
                }
                val ordered = clickable.filter { it.boundsInRoot.top >= groupTop.values.min() }.sortedBy { it.boundsInRoot.top }.mapNotNull(::rowOf)
                assertEquals(layout.rows.last().second, ordered.takeLast(layout.rows.last().second.size),
                    "$name: About & Help are the last rows of Settings")
                val expected = layout.rows.flatMap { it.second }.toSet()
                for (label in knownLabels - expected) {
                    assertTrue(clickable.none { rowOf(it) == label }, "$name: $label has no page here and must be absent")
                }
                assertTrue(clickable.none { text(it).contains("Linked services", ignoreCase = true) || text(it).contains("Simkl", ignoreCase = true) },
                    "$name: Linked services / Simkl must not appear in Settings")
                if (layout.kind == Kind.Web) assertTrue(nodes.any { text(it) == "Settings" }, "the web rail is titled Settings")
            } finally { scene.close() }
        }
    }

    @Test fun signOutAndDeleteAccountCloseTheAccountGroup() {
        for (layout in layouts) {
            val scene = scene(layout)
            try {
                val account = layout.rows.first { it.first == SettingsGroup.Account }.second
                val tail = if (layout.kind == Kind.Tv) listOf("Sign out") else listOf("Sign out", "Delete account")
                assertEquals(tail, account.takeLast(tail.size), "${layout.kind}: the Account group ends with ${tail.joinToString(" then ")}")
                val rows = render(scene).filter { it.config.contains(SemanticsActions.OnClick) && (layout.kind != Kind.Tv || it.boundsInRoot.left < 560f) }
                    .sortedBy { it.boundsInRoot.top }.mapNotNull(::rowOf)
                assertTrue(rows.indexOf("Sign out") > rows.indexOf("Add-ons"), "${layout.kind}: Sign out follows Add-ons")
                assertTrue(rows.indexOf(tail.last()) < rows.indexOf("About"), "${layout.kind}: About sits below the Account group")
            } finally { scene.close() }
        }
    }

    private fun scene(layout: Layout, changeServer: () -> Unit = {}) = ImageComposeScene(layout.width, sceneHeight, Density(1f)) {
        val downloads = if (layout.downloads) FakeDownloads().actions() else null
        ViptvTheme(layout.kind == Kind.Tv) { CompositionLocalProvider(LocalDownloadActions provides downloads) {
            Surface(Modifier.fillMaxSize(), color = Palette.background) {
                if (layout.kind == Kind.Tv) SettingsScreen(false, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}, {}, {},
                    profile = Profile("1", "Viewer", null), television = true,
                    tvPreferences = TvSettingsPreferences(), changeTvPreferences = { _, _ -> },
                    tvProfilePage = { _, _, _, _ -> Text("profile page") }, changeServer = changeServer)
                else SettingsScreen(false, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}, {}, {},
                    profile = Profile("1", "Viewer", null),
                    account = { Text("account page") },
                    parental = { Text("parental page") },
                    preferences = { Text("preferences page") },
                    sectionPreferences = { _, _ -> Text("preferences page") },
                    stremioImport = if (layout.stremio) ({ _, _, _ -> }) else null,
                    addDevice = { _, _ -> Text("add device page") },
                    householdPin = { Text("household pin page") },
                    deleteAccount = { _ -> Text("delete account page") },
                    sourceIntegrations = { _, _, _ -> Text("source integrations page") },
                    devices = if (layout.devices) ({ _, _ -> }) else null,
                    vodMatches = { _ -> Text("vod matches page") },
                    desktop = layout.kind == Kind.Desktop, browser = layout.kind == Kind.Web,
                    changeServer = changeServer.takeIf { layout.kind != Kind.Web })
            }
        } }
    }

    @Test fun changeServerActsWithoutADialogOrASettingsPage() {
        for (layout in layouts.filter { it.kind != Kind.Web }) {
            var changed = 0
            val scene = scene(layout) { changed++ }
            try {
                val row = render(scene).first { it.config.contains(SemanticsActions.OnClick) && rowOf(it) == "Change server" }
                row.config[SemanticsActions.OnClick].action!!.invoke()
                assertEquals(1, changed, "${layout.kind}: the row acts at once")
                assertTrue(render(scene).any { rowOf(it) == "Sign out" }, "${layout.kind}: Settings stays as it is")
            } finally { scene.close() }
        }
    }

    private fun render(scene: ImageComposeScene): List<SemanticsNode> {
        var frame = 0L
        repeat(12) { scene.render(frame++ * 16_666_667L).close() }
        return scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    }

    private fun text(node: SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    // A row's node carries its label plus any note, so the label is a prefix of the merged text.
    private fun rowOf(node: SemanticsNode): String? {
        val label = text(node)
        return knownLabels.filter { label == it || label.startsWith("$it ") }.maxByOrNull { it.length }
    }
}
