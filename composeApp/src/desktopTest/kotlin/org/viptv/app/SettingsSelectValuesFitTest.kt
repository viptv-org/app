package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import kotlin.test.*
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Monitor
import org.junit.Rule
import org.viptv.app.components.FilterBar
import org.viptv.app.components.SearchableSelect
import org.viptv.app.components.SelectOption
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamRefresh
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.features.settings.PhoneProfilePreferences
import org.viptv.app.features.settings.ProfilePageActions
import org.viptv.app.features.settings.ProfilePageValues
import org.viptv.app.features.settings.ProfileSettingsPage
import org.viptv.app.features.settings.TvProfileSettingsPage
import org.viptv.app.features.settings.ProfilePreferencesSettings
import org.viptv.app.features.settings.SettingsItem
import org.viptv.app.features.settings.SettingsScreen
import org.viptv.app.features.settings.TvVodMatchesSettings
import org.viptv.app.features.settings.TvXtreamConnections
import org.viptv.app.features.settings.VodMatchesSettings
import org.viptv.app.features.settings.XtreamConnectionsSettings
import org.viptv.app.features.settings.tvSettings
import org.viptv.app.state.VodMatchProvider
import org.viptv.app.state.VodMatchesState
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme

@OptIn(ExperimentalComposeUiApi::class)
class SettingsSelectValuesFitTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Layout(val surface: TestSurface, val heightDp: Int = surface.heightDp) {
        val name get() = surface.name
        val television get() = surface.television
        val pointer get() = surface.pointer
        val browser get() = surface.browser
    }

    private val layouts = listOf(Layout(Surfaces.phone, 1400), Layout(Surfaces.phoneLargeFont, 1400), Layout(Surfaces.webPhone, 1400),
        Layout(Surfaces.desktop1280, 1100), Layout(Surfaces.webHiDpi, 1100), Layout(Surfaces.tv), Layout(Surfaces.tvLargeText))

    private val sections = listOf(null, "Profile", "Playback", "Subtitles & audio", "Xtream connections", "VOD matches")

    private val preferences = ProfilePreferences(preferred_audio_language = "pt", preferred_subtitle_language = "id",
        subtitle_mode = "foreign", source_selection = "ask", hdr_preference = "any")
    private val connections = listOf(XtreamConnection(1, "Living room IPTV", XtreamScopes(), false, XtreamRefresh("idle", null)))
    private val vodMatches = VodMatchesState(providers = listOf(VodMatchProvider(7, "Living room IPTV")), providerId = 7,
        type = "series", loaded = true)
    private val profile = ProfilePageValues(profile = Profile("2", "Child", null), local = false, kids = true, maxAge = 10,
        approvedTitles = 12, householdUnlocked = true, audioLanguage = "Português (Brasil)",
        subtitleLanguage = "Português (Brasil)", policy = parentKids(true, 10, "PG-13", "TV-14"))

    @Test fun noSettingsSelectValueIsEllipsizedOnAnyLayout() {
        val failures = layouts.flatMap { layout -> sections.flatMap { section ->
            ellipsized(layout, section).map { "${layout.name} / ${section ?: "Settings"}: \"$it\"" }
        } }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", prefix = "${failures.size} settings values are cut:\n"))
    }

    private fun ellipsized(layout: Layout, section: String?): List<String> {
        var frame = 0L
        val scene = layout.surface.scene(deterministicImages, layout.heightDp) {
            ViptvTheme(television = layout.television, pointer = layout.pointer) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) { settings(layout, section) }
            }
        }
        try {
            repeat(30) { scene.render(frame++ * 16_666_667L).close() }
            scene.capture("VIPTV_SELECT_CAPTURE_DIR", layout.surface,
                (section ?: "Settings").replace(Regex("[^A-Za-z]+"), "-").lowercase(), frame++ * 16_666_667L)
            return scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }.mapNotNull { node ->
                val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
                text?.takeIf { it.isNotBlank() && node.layout()?.cut() == true }
            }.distinct()
        } finally { scene.close() }
    }

    @Test fun theSettingsListRowValueWraps() {
        var frame = 0L
        val scene = Surfaces.phone.scene(deterministicImages, 400) {
            ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                SettingsItem("Watch on TV", Lucide.Monitor, subtitle = "Use this phone as a Vizio TV remote",
                    value = "Living room television, second floor") {}
            } }
        }
        try {
            repeat(12) { scene.render(frame++ * 16_666_667L).close() }
            val cut = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }.mapNotNull { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.takeIf { node.layout()?.cut() == true }
            }
            assertTrue(cut.isEmpty(), "cut settings list values: $cut")
        } finally { scene.close() }
    }

    @Test fun filterStripChipsKeepTheWholeValueOnOneLine() {
        val values = listOf("Living room IPTV — sports, news and kids", "Documentaries and nature", "Portuguese (pt)")
        val failures = layouts.flatMap { layout ->
            var frame = 0L
            val scene = layout.surface.scene(deterministicImages, 400) {
                ViptvTheme(television = layout.television, pointer = layout.pointer) {
                    Surface(Modifier.fillMaxSize(), color = Palette.background) {
                        FilterBar { values.forEachIndexed { index, value -> item(key = index) {
                            SearchableSelect("Group", listOf(SelectOption(value, value)), listOf(value), {}, anyLabel = null)
                        } } }
                    }
                }
            }
            try {
                repeat(30) { scene.render(frame++ * 16_666_667L).close() }
                scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }.mapNotNull { node ->
                    val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: return@mapNotNull null
                    val layoutResult = node.layout() ?: return@mapNotNull null
                    "${layout.name}: \"$text\" (${layoutResult.lineCount} lines)".takeIf { layoutResult.lineCount > 1 || layoutResult.cut() }
                }
            } finally { scene.close() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", prefix = "${failures.size} strip chips wrap or cut:\n"))
    }

    @Composable
    private fun settings(layout: Layout, section: String?) {
        val snapshot = PreferencesSnapshot(9, preferences)
        SettingsScreen(local = false, addons = emptyList(), enabledAddonIds = emptySet(), busy = false, error = null,
            sessionNotice = null, install = {}, toggle = { _, _ -> }, remove = {}, profiles = {}, leave = {},
            television = layout.television, initialSection = section, browser = layout.browser,
            watchOnTvValue = "Living room television, second floor",
            profilePage = { settingsLayout -> ProfileSettingsPage(profile, false, null, 0L, null, ProfilePageActions(), settingsLayout) },
            tvProfilePage = { first, sidebar, scale, _ ->
                TvProfileSettingsPage(profile, false, null, 0L, null, ProfilePageActions(), scale, first, sidebar) {}
            },
            tvPreferences = preferences.tvSettings(), changeTvPreferences = { _, _ -> },
            sectionPreferences = { name, compact ->
                if (compact && !layout.browser) PhoneProfilePreferences(name, snapshot, false, null, {}, {})
                else ProfilePreferencesSettings(name, snapshot, false, null, {}, {})
            },
            xtreamConnections = { compact, back ->
                XtreamConnectionsSettings(connections, 1L, false, null, null, canManage = true, manageNote = null,
                    compact = compact, back = back, request = {}, create = { _, _, _, _, _ -> }, update = { _, _, _ -> },
                    replacePassword = { _, _ -> }, sync = {}, setDefault = {}, remove = {})
            },
            tvXtreamConnections = { first, sidebar, scale ->
                TvXtreamConnections(connections, 1L, false, null, null, canManage = true, manageNote = null, scale = scale,
                    first = first, sidebar = sidebar, request = {}, create = { _, _, _, _, _ -> }, update = { _, _, _ -> },
                    replacePassword = { _, _ -> }, sync = {}, setDefault = {}, remove = {})
            },
            vodMatches = { compact -> VodMatchesSettings(vodMatches, {}, {}, {}, {}, {}, {}, {}, {}, {}, compact = compact) },
            tvVodMatches = { first, sidebar, scale -> TvVodMatchesSettings(vodMatches, scale, first, sidebar, {}, {}, {}, {}, {}, {}, {}, {}, {}) })
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private fun SemanticsNode.layout(): TextLayoutResult? {
        if (!config.contains(SemanticsActions.GetTextLayoutResult)) return null
        val results = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.firstOrNull()
    }

    private fun TextLayoutResult.cut() = multiParagraph.didExceedMaxLines ||
        (0 until lineCount).any { isLineEllipsized(it) } || overflowsWidth()
}
