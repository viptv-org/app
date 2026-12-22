package org.viptv.app

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.layout.fillMaxSize
import org.junit.Rule
import org.viptv.app.connection.SourceCredentialField
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceIntegrationSnapshot
import org.viptv.app.connection.SourceProviderChoice
import org.viptv.app.connection.XtreamAccountInfo
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamRefresh
import org.viptv.app.connection.XtreamRefreshCounts
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.features.settings.SourceIntegrationSettings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class SourceIntegrationsUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val connection = XtreamConnection(1, "Living room", XtreamScopes(), true,
        XtreamRefresh("succeeded", null, counts = XtreamRefreshCounts(7300, 12416, 1527)), true, 3,
        XtreamAccountInfo(status = "Active", expDate = "1767225600", activeCons = 1, maxConnections = 3,
            allowedOutputFormats = listOf("ts", "m3u8"), serverHost = "provider.example"))
    private val snapshot = SourceIntegrationSnapshot(listOf(
        SourceIntegrationSchema("xtream", "Xtream live TV", "Ready", runtime_enabled = true),
        SourceIntegrationSchema("m3u", "M3U playlist", "Ready", runtime_enabled = true),
        SourceIntegrationSchema("viptv_sources", "VIPTV Sources", "Needs configuration", runtime_enabled = true),
    ), revision = 2)

    private fun scene() = ImageComposeScene(430, 2600, Density(1f)) {
        ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) {
            SourceIntegrationSettings(snapshot, false, null, {}, { _, _ -> }, {}, profileName = "Parent",
                xtreamConnections = listOf(connection), xtreamDefaultLive = connection.id)
        } }
    }

    private fun frames(scene: ImageComposeScene) = repeat(16) { scene.render(it * 16_666_667L).close() }
    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    @Test fun thePageUnifiesXtreamAccountsAndPlaylistsWithoutDuplicatingXtream() {
        val scene = scene()
        try {
            frames(scene)
            val labels = nodes(scene).map(::text)
            assertTrue(labels.any { it == "IPTV & Xtream accounts" }, "the Xtream section is here: $labels")
            assertTrue(labels.any { it == "Add Xtream account" })
            assertTrue(labels.any { it == "M3U playlists & VIPTV Sources" })
            assertTrue(labels.any { it.contains("Living room") })
            assertTrue(labels.any { it == "XXX filtered" }, "the adult filter pill shows")
            assertTrue(labels.any { it == "1 / 3 streams" }, "connection info shows active and max streams")
            assertTrue(labels.any { it == "7,300 live · 12,416 movies · 1,527 series" }, "catalog counts show")
            assertTrue(labels.any { it == "Check info" }, "the check action is offered")
            assertFalse(labels.any { it == "Xtream live TV" }, "the standalone Xtream schema is not duplicated")
            assertTrue(labels.any { it == "M3U playlist" }, "M3U stays in the playlist section")
        } finally { scene.close() }
    }

    @Test fun savingFromSettingsKeepsTheFormOpenUntilSuccessShowsBusyAndKeepsItsError() {
        val schema = SourceIntegrationSchema("vsources", "VIPTV Sources", "NeedsConfiguration", true,
            listOf(SourceCredentialField("tmdb_api_key", "TMDB API key", required = true, secret = true)),
            provider_choices = listOf(SourceProviderChoice("provider-1", "Provider 1")))
        val integration = SourceIntegrationSnapshot(listOf(schema), revision = 1)
        var pending by mutableStateOf(false)
        var failure by mutableStateOf<String?>(null)
        var saves = 0
        var saved: JsonObject? = null
        val form = ImageComposeScene(430, 1000, Density(1f)) {
            ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                SourceIntegrationSettings(integration, false, null, {}, { _, configuration ->
                    saves++; saved = configuration; failure = null; pending = true
                }, {}, profileName = "Parent", configurePending = { pending }, configureError = { failure })
            } }
        }
        var frame = 0L
        fun advance() = repeat(16) { form.render(frame++ * 16_666_667L).close() }
        try {
            advance()
            val configure = nodes(form).single { text(it) == "Configure" && it.config.contains(SemanticsActions.OnClick) }
            assertTrue(configure.config[SemanticsActions.OnClick].action!!.invoke())
            advance()
            val field = nodes(form).single { it.config.contains(SemanticsActions.SetText) }
            assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("fixture-key")))
            advance()
            assertTrue(nodes(form).last { text(it) == "Save" && it.config.contains(SemanticsActions.OnClick) }
                .config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(1, saves)
            assertEquals("fixture-key", saved?.get("tmdb_api_key")?.jsonPrimitive?.content)
            advance()
            assertTrue(nodes(form).any { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) == ProgressBarRangeInfo.Indeterminate },
                "the form shows the save running")
            assertTrue(nodes(form).any { text(it) == "Save" }, "the form stays open while saving")
            pending = false
            failure = "TMDB rejected this API key. Check the key and try again."
            advance()
            assertTrue(nodes(form).any { text(it) == failure }, "the failure shows beside the form")
            assertTrue(nodes(form).any { it.config.contains(SemanticsActions.SetText) }, "the form stays open after a failure")
            assertTrue(nodes(form).last { text(it) == "Save" && it.config.contains(SemanticsActions.OnClick) }
                .config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(2, saves)
            advance()
            pending = false
            advance()
            assertFalse(nodes(form).any { it.config.contains(SemanticsActions.SetText) }, "the form closes after success")
        } finally { form.close() }
    }

    @Test fun theAddAccountFormDefaultsAdultFilteringOn() {
        val scene = scene()
        try {
            frames(scene)
            val add = nodes(scene).first { text(it) == "Add Xtream account" && it.config.contains(SemanticsActions.OnClick) }
            assertTrue(add.config[SemanticsActions.OnClick].action!!.invoke())
            frames(scene)
            val labels = nodes(scene).map(::text)
            assertTrue(labels.any { it == "Hide adult / XXX content" }, "the add form carries the adult filter toggle: $labels")
        } finally { scene.close() }
    }
}
