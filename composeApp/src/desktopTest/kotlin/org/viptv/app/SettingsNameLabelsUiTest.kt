@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Monitor
import org.junit.Rule
import org.viptv.app.connection.AddonTrackingConsent
import org.viptv.app.connection.AddonTrackingOverlap
import org.viptv.app.connection.AddonTrackingState
import org.viptv.app.connection.AddonTrackingStatus
import org.viptv.app.connection.Gateway
import org.viptv.app.connection.GatewaySnapshot
import org.viptv.app.connection.Profile
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceIntegrationSnapshot
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamRefresh
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.downloads.DownloadSettings
import org.viptv.app.downloads.DownloadState
import org.viptv.app.features.downloads.DownloadRow
import org.viptv.app.features.downloads.DownloadSettingsPage
import org.viptv.app.features.downloads.DownloadsScreen
import org.viptv.app.features.entry.MobileProfiles
import org.viptv.app.features.settings.AccountDeviceRow
import org.viptv.app.features.settings.AddonSettingsRow
import org.viptv.app.features.settings.GatewaySettings
import org.viptv.app.features.settings.ProfilePageActions
import org.viptv.app.features.settings.ProfilePageValues
import org.viptv.app.features.settings.ProfileSettingsPage
import org.viptv.app.features.settings.SettingsItem
import org.viptv.app.features.settings.SettingsLayout
import org.viptv.app.features.settings.SourceIntegrationSettings
import org.viptv.app.features.settings.XtreamConnectionsSettings
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.IntegrationConnection
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

@TestTimeout(300)
class SettingsNameLabelsUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val widths = listOf(320, 390)
    private val scales = listOf(1f, 1.3f, 2f)
    private val longName = "Harbor Family Television"
    private val connection = XtreamConnection(1, "Harbor TV", XtreamScopes(true, true, true, true), true,
        XtreamRefresh("succeeded", null), filterAdult = true)
    private val snapshot = SourceIntegrationSnapshot(listOf(
        SourceIntegrationSchema("m3u", "Harbor Playlist", "Ready", runtime_enabled = true, connection_id = "c1"),
        SourceIntegrationSchema("vsources", "VIPTV Sources", "NeedsConfiguration", runtime_enabled = true),
        SourceIntegrationSchema("xtream", "Xtream live TV", "Ready", runtime_enabled = true),
    ), revision = 1)
    private val addon = IntegrationConnection("addon:1", "stremio", "1", null, "Harbor Catalog and Watch Activity Add-on",
        true, 1, listOf(Capability.SOURCES, Capability.TRACKING))
    private val tracking = AddonTrackingStatus(
        tracking = true, events = listOf("player", "library"), scopeFingerprint = "fp", state = AddonTrackingState.Active,
        dispatch = true, profileId = "1", kids = false, profileEnabled = true, consented = true, nativeOverlapOptIn = false,
        consent = AddonTrackingConsent(granted = true, stored = true, needsReconsent = false, coversCurrentScope = true, scopeFingerprint = "fp", nativeOverlapOptIn = false),
        overlap = AddonTrackingOverlap(provider = null, providerName = null, linked = false, optIn = false, dispatchAllowed = true),
        provider = null, providerName = null,
    )
    private val device = org.viptv.app.connection.AccountDevice("device-1", longName, "tv", 1L, current = false, can_sign_out = true, can_rename = true)
    private val gateway = Gateway("g1", longName, "https://gateway.example", "harbor", 10, true, 1, can_manage = true)
    private val profileValues = ProfilePageValues(
        profile = Profile("2", longName, null), local = false, kids = true, maxAge = 10, approvedTitles = 12,
        householdUnlocked = true, audioLanguage = "Português (Brasil)", subtitleLanguage = "Português (Brasil)",
        policy = parentKids(true, 10, "PG-13", "TV-14"),
    )

    private fun scene(width: Int, scale: Float, padding: Int = 16, height: Int = 5200, content: @Composable () -> Unit) =
        uiScene(width, height, Density(1f, scale)) {
            ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                Box(Modifier.fillMaxSize().padding(horizontal = padding.dp, vertical = 8.dp)) { Column { content() } }
            } }
        }

    private fun render(scene: ImageComposeScene) = repeat(20) { scene.renderFrame(it * 16_666_667L) }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }

    private fun label(node: SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    private fun node(scene: ImageComposeScene, expected: String): SemanticsNode =
        nodes(scene).firstOrNull { label(it) == expected } ?: error("no node '$expected'")

    private fun layout(node: SemanticsNode): TextLayoutResult? {
        if (!node.config.contains(SemanticsActions.GetTextLayoutResult)) return null
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.firstOrNull()
    }

    private fun problems(scene: ImageComposeScene, width: Int, tag: String): List<String> {
        val found = mutableListOf<String>()
        for (node in nodes(scene)) {
            val layout = layout(node) ?: continue
            val label = label(node)
            if (label.isBlank()) continue
            val paragraph = layout.multiParagraph
            if (label.length > 1 && layout.size.height > 0f && paragraph.height > layout.size.height + 1f)
                found += "$tag '$label': cut vertically (${layout.size.height.toInt()} of ${paragraph.height.toInt()})"
            if (layout.overflowsWidth()) found += "$tag '$label': overflows width"
            val content = layout.layoutInput.text.text
            (1 until layout.lineCount).firstOrNull { line ->
                val split = layout.getLineEnd(line - 1)
                split in 1 until content.length && content[split - 1].isLetterOrDigit() && content[split].isLetterOrDigit()
            }?.let { line -> found += "$tag '$label': breaks mid-word at line $line" }
            val bounds = node.boundsInRoot
            if (bounds.left < -0.5f || bounds.right > width + 0.5f) found += "$tag '$label': outside at $bounds"
        }
        return found
    }

    private fun capture(scene: ImageComposeScene, name: String) {
        val dir = System.getenv("VIPTV_NAME_LABELS_CAPTURE_DIR") ?: return
        val target = File(dir).apply { mkdirs() }
        scene.render(500_000_000L).use { image -> image.encodeToData()!!.use { File(target, "$name.png").writeBytes(it.bytes) } }
    }

    private fun cases(): List<Pair<String, @Composable () -> Unit>> = listOf(
        "xtream-account" to {
            SourceIntegrationSettings(snapshot, true, false, null, true, listOf(connection), null, {}, { _, _, _ -> }, {}, profileName = "Parent",
                xtreamDefaultLive = connection.id)
        },
        "xtream-legacy" to {
            XtreamConnectionsSettings(listOf(connection), connection.id, false, null, null, canManage = true, manageNote = "",
                compact = true, back = {}, request = {}, create = { _, _, _, _, _, _ -> }, update = { _, _, _, _ -> },
                replacePassword = { _, _, _ -> }, sync = {}, setDefault = {}, remove = {})
        },
        "addon-compact" to {
            AddonSettingsRow(addon, true, false, true, {}, {}, configurable = true, reconfigure = {}, compact = true, tracking = tracking)
        },
        "addon-wide" to {
            AddonSettingsRow(addon, true, false, true, {}, {}, configurable = true, reconfigure = {}, compact = false, tracking = tracking)
        },
        "device-compact" to {
            Surface(color = Palette.surface) { AccountDeviceRow(device, 2_000_000L, true, true, FocusRequester(), { }, null, { }) }
        },
        "device-wide" to {
            Surface(color = Palette.surface) { AccountDeviceRow(device, 2_000_000L, true, false, FocusRequester(), { }, { }, { }) }
        },
        "gateway" to {
            GatewaySettings(GatewaySnapshot(listOf(gateway)), emptyMap(), emptyMap(), false, null, null, null, null,
                {}, {}, { _, _ -> }, {}, { _, _, _ -> }, { _, _ -> }, {})
        },
        "profile-page" to {
            ProfileSettingsPage(profileValues, false, null, 0L, null, ProfilePageActions(), SettingsLayout.Phone)
        },
        "profiles-tiles" to {
            MobileProfiles(listOf(Profile("2", longName, null, locked = true)), false, null, true, false, {}, {}, {}, {}, add = {})
        },
        "settings-item" to {
            Surface(color = Palette.surface) {
                SettingsItem("Watch on TV", Lucide.Monitor, subtitle = "Use this phone as a Vizio TV remote",
                    value = "Living room television, second floor") {}
            }
        },
        "download-settings" to {
            val fake = FakeDownloads(settings = DownloadSettings())
            DownloadSettingsPage(fake, compact = true)
        },
        "downloads-screen" to {
            val card = FakeDownloads.episode(1, 3, title = "The Long Harbor Detective Chronicles", series = "tt-harbor")
            val item = FakeDownloads.item(card, DownloadState.Completed, done = 2L * FakeDownloads.GIB,
                watchedAt = FakeDownloads.NOW - 3_600_000L, expiresAt = FakeDownloads.NOW + 20 * 3_600_000L, seriesTitle = "Harbor Precinct")
            val fake = FakeDownloads(listOf(item))
            DownloadsScreen(fake.actions(), offline = false, browse = {}, showTitle = false)
        },
        "download-row" to {
            val card = FakeDownloads.episode(1, 3, title = "The Long Harbor Detective Chronicles", series = "tt-harbor")
            val item = FakeDownloads.item(card, DownloadState.Downloading, done = FakeDownloads.GIB)
            DownloadRow(item, FakeDownloads(listOf(item)).actions(), DownloadSettings(), FakeDownloads.NOW, {})
        },
    )

    @Test fun everyNameLabelRowKeepsWordsWholeAtPhoneWidthsAndTextSizes() {
        val failures = mutableListOf<String>()
        for ((name, content) in cases()) {
            val padding = if (name == "xtream-account" || name == "gateway" || name.startsWith("addon") || name == "settings-item") 16 else 0
            for (width in widths) for (scale in scales) {
                val scene = scene(width, scale, padding = padding, content = content)
                try {
                    render(scene)
                    capture(scene, "${name.replace('-', '_')}_${width}_${scale}x")
                    failures += problems(scene, width, "$name $width @${scale}x")
                } finally { scene.close() }
            }
        }
        assertTrue(failures.isEmpty(), failures.distinct().joinToString("\n", prefix = "${failures.size} problems:\n"))
    }

    @Test fun labelsMoveBelowTheNameWhenTheyDoNotFit() {
        fun check(width: Int, scale: Float, padding: Int, content: @Composable () -> Unit, vararg pairs: Pair<String, String>) {
            val scene = scene(width, scale, padding = padding, content = content)
            try {
                render(scene)
                for ((name, label) in pairs) {
                    val first = node(scene, name)
                    val second = node(scene, label)
                    assertTrue(second.boundsInRoot.top >= first.boundsInRoot.bottom - 1f,
                        "$label should sit below $name at $width @${scale}x: ${first.boundsInRoot} vs ${second.boundsInRoot}")
                }
            } finally { scene.close() }
        }
        val xtream = @Composable {
            SourceIntegrationSettings(snapshot, true, false, null, true, listOf(connection), null, {}, { _, _, _ -> }, {}, profileName = "Parent",
                xtreamDefaultLive = connection.id)
        }
        check(390, 1f, 16, xtream, "Harbor TV" to "Active")
        check(320, 2f, 16, xtream, "Harbor TV" to "Default live", "VIPTV Sources" to "Needs configuration")
        val legacy = @Composable {
            XtreamConnectionsSettings(listOf(connection), connection.id, false, null, null, canManage = true, manageNote = "",
                compact = true, back = {}, request = {}, create = { _, _, _, _, _, _ -> }, update = { _, _, _, _ -> },
                replacePassword = { _, _, _ -> }, sync = {}, setDefault = {}, remove = {})
        }
        check(320, 2f, 0, legacy, "Harbor TV" to "Default live", "Refresh list" to "1 connection")
        val profile = @Composable {
            ProfileSettingsPage(profileValues, false, null, 0L, null, ProfilePageActions(), SettingsLayout.Phone)
        }
        check(320, 2f, 0, profile, "Maturity limit" to "Movies up to PG-13 · Series up to TV-14")
        val settingsItem = @Composable {
            Surface(color = Palette.surface) {
                SettingsItem("Watch on TV", Lucide.Monitor, subtitle = "Use this phone as a Vizio TV remote",
                    value = "Living room television, second floor") {}
            }
        }
        check(320, 2f, 0, settingsItem, "Watch on TV" to "Living room television, second floor",
            "Use this phone as a Vizio TV remote" to "Living room television, second floor")
        val downloadSettings = @Composable {
            DownloadSettingsPage(FakeDownloads(settings = DownloadSettings()), compact = true)
        }
        check(320, 2f, 0, downloadSettings, "Delete watched downloads" to "After 1 day")
    }
}
