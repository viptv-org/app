package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import java.io.File
import kotlin.test.*
import org.junit.Rule
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamRefresh
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.features.settings.PhoneProfilePreferences
import org.viptv.app.features.settings.ProfilePreferencesSettings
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

    private class Layout(val name: String, val width: Int, val height: Int, val television: Boolean = false,
        val pointer: Boolean = true, val browser: Boolean = true)

    private val layouts = listOf(
        Layout("phone-app", 390, 1400, pointer = false, browser = false),
        Layout("phone-web", 390, 1400),
        Layout("desktop-1280", 1280, 1100),
        Layout("desktop-1440", 1440, 1100),
        Layout("tv", 1920, 1080, television = true, pointer = false, browser = false))

    private val sections = listOf("Playback", "Subtitles & audio", "Xtream connections", "VOD matches")

    private val preferences = ProfilePreferences(preferred_audio_language = "pt", preferred_subtitle_language = "id",
        subtitle_mode = "foreign", source_selection = "ask", hdr_preference = "any")
    private val connections = listOf(XtreamConnection(1, "Living room IPTV", XtreamScopes(), false, XtreamRefresh("idle", null)))
    private val vodMatches = VodMatchesState(providers = listOf(VodMatchProvider(7, "Living room IPTV")), providerId = 7,
        type = "series", loaded = true)

    @Test fun noSettingsSelectValueIsEllipsizedOnAnyLayout() {
        val failures = layouts.flatMap { layout -> sections.flatMap { section ->
            ellipsized(layout, section).map { "${layout.name} / $section: \"$it\"" }
        } }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", prefix = "${failures.size} settings values are cut:\n"))
    }

    private fun ellipsized(layout: Layout, section: String): List<String> {
        var frame = 0L
        val scene = ImageComposeScene(layout.width, layout.height, Density(1f)) {
            ViptvTheme(television = layout.television, pointer = layout.pointer) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) { settings(layout, section) }
            }
        }
        try {
            repeat(30) { scene.render(frame++ * 16_666_667L).close() }
            System.getenv("VIPTV_SELECT_CAPTURE_DIR")?.let { path ->
                File(path).mkdirs()
                scene.render(frame++ * 16_666_667L).use { image ->
                    image.encodeToData()!!.use { File(path, "${layout.name}-${section.replace(Regex("[^A-Za-z]+"), "-").lowercase()}.png").writeBytes(it.bytes) }
                }
            }
            return scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }.mapNotNull { node ->
                val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
                text?.takeIf { it.isNotBlank() && node.layout()?.cut() == true }
            }.distinct()
        } finally { scene.close() }
    }

    @Composable
    private fun settings(layout: Layout, section: String) {
        val snapshot = PreferencesSnapshot(9, preferences)
        SettingsScreen(local = false, addons = emptyList(), enabledAddonIds = emptySet(), busy = false, error = null,
            sessionNotice = null, install = {}, toggle = { _, _ -> }, remove = {}, profiles = {}, leave = {},
            television = layout.television, initialSection = section, browser = layout.browser,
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
        (0 until lineCount).any { isLineEllipsized(it) || getLineRight(it) - getLineLeft(it) > size.width + 1f }
}
