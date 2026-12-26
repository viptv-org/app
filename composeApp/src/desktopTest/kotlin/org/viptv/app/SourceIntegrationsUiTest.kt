package org.viptv.app

import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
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
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.features.settings.SourceIntegrationSettings
import org.viptv.app.state.PendingMutations
import org.viptv.app.state.sourceIntegrationConfigureTarget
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
            SourceIntegrationSettings(snapshot, true, false, null, true, listOf(connection), null, {}, { _, _, _ -> }, {}, profileName = "Parent",
                xtreamDefaultLive = connection.id)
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

    private val vsourcesSchema = SourceIntegrationSchema("vsources", "VIPTV Sources", "NeedsConfiguration", true,
        listOf(SourceCredentialField("tmdb_api_key", "TMDB API key", required = true, secret = true)),
        provider_choices = listOf(SourceProviderChoice("provider-1", "Provider 1")))

    private class FormScene(snapshot: SourceIntegrationSnapshot, configure: (String, JsonObject, () -> Unit) -> Unit,
        configurePending: () -> Boolean = { false }, configureError: () -> String? = { null }) : AutoCloseable {
        private var frame = 0L
        val scene = ImageComposeScene(430, 1000, Density(1f)) {
            ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                val target = sourceIntegrationConfigureTarget("vsources")
                val running = PendingMutations().let { if (configurePending()) it.starting(target) else configureError()?.let { reason -> it.unanswered(target, reason) } ?: it }
                CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(running)) {
                    SourceIntegrationSettings(snapshot, true, false, null, false, null, null, {}, configure, {}, profileName = "Parent")
                }
            } }
        }
        fun advance() = repeat(16) { scene.render(frame++ * 16_666_667L).close() }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        fun textField() = nodes().firstOrNull { it.config.contains(SemanticsActions.SetText) }
        fun clickConfigure(index: Int = 0) {
            scene.clickWhenReady(what = "Configure ${index + 1}") {
                nodes().filter { text(it) == "Configure" && it.config.contains(SemanticsActions.OnClick) }
                    .sortedBy { it.boundsInRoot.top }.getOrNull(index)
            }
            advance()
        }
        fun typeKey(value: String) {
            val field = requireNotNull(textField())
            assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)))
            advance()
        }
        fun clickSave() {
            scene.clickWhenReady(what = "Save") {
                nodes().lastOrNull { text(it) == "Save" && it.config.contains(SemanticsActions.OnClick) }
            }
        }
        override fun close() = scene.close()
    }

    @Test fun savingFromSettingsKeepsTheFormOpenUntilSuccessShowsBusyAndKeepsItsError() {
        val integration = SourceIntegrationSnapshot(listOf(vsourcesSchema), revision = 1)
        var pending by mutableStateOf(false)
        var failure by mutableStateOf<String?>(null)
        var saves = 0
        var saved: JsonObject? = null
        var savedCallback: (() -> Unit)? = null
        FormScene(integration, { _, configuration, onSaved ->
            saves++; saved = configuration; failure = null; pending = true; savedCallback = onSaved
        }, { pending }, { failure }).use { form ->
            form.advance()
            form.clickConfigure()
            form.typeKey("fixture-key")
            form.clickSave()
            assertEquals(1, saves)
            assertEquals("fixture-key", saved?.get("tmdb_api_key")?.jsonPrimitive?.content)
            form.advance()
            assertTrue(form.nodes().any { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) == ProgressBarRangeInfo.Indeterminate },
                "the form shows the save running")
            assertTrue(form.nodes().any { form.text(it) == "Save" }, "the form stays open while saving")
            pending = false
            failure = "TMDB rejected this API key. Check the key and try again."
            form.advance()
            assertTrue(form.nodes().any { form.text(it) == failure }, "the failure shows beside the form")
            assertTrue(form.textField() != null, "the form stays open after a failure")
            form.clickSave()
            assertEquals(2, saves)
            form.advance()
            pending = false
            requireNotNull(savedCallback).invoke()
            form.advance()
            assertNull(form.textField(), "the form closes after the save succeeds")
        }
    }

    @Test fun anInstantSuccessClosesTheFormWithoutWaitingForAPendingFrame() {
        val integration = SourceIntegrationSnapshot(listOf(vsourcesSchema), revision = 1)
        var saves = 0
        FormScene(integration, { _, _, onSaved -> saves++; onSaved() }).use { form ->
            form.advance()
            form.clickConfigure()
            form.typeKey("fixture-key")
            form.clickSave()
            assertEquals(1, saves)
            form.advance()
            assertNull(form.textField(), "a synchronous success closes the form")
        }
    }

    @Test fun aCancelledSaveLeavesTheFormOpenWithoutAFailure() {
        val integration = SourceIntegrationSnapshot(listOf(vsourcesSchema), revision = 1)
        var pending by mutableStateOf(false)
        var failure by mutableStateOf<String?>(null)
        var savedCallback: (() -> Unit)? = null
        FormScene(integration, { _, _, onSaved -> pending = true; failure = null; savedCallback = onSaved },
            { pending }, { failure }).use { form ->
            form.advance()
            form.clickConfigure()
            form.typeKey("fixture-key")
            form.clickSave()
            form.advance()
            assertTrue(form.nodes().any { form.text(it) == "Save" }, "the form is open while saving")
            pending = false
            form.advance()
            assertTrue(form.nodes().any { form.text(it) == "Save" }, "settled cancellation keeps the form open")
            assertNull(failure)
            assertTrue(savedCallback != null)
            assertTrue(form.textField() != null)
        }
    }

    @Test fun aRetriedSaveCallbackDoesNotCloseAnotherPluginsForm() {
        val second = SourceIntegrationSchema("m3u", "M3U playlist", "NeedsConfiguration", true,
            listOf(SourceCredentialField("playlist_url", "Playlist URL", required = true, secret = true)))
        val integration = SourceIntegrationSnapshot(listOf(vsourcesSchema, second), revision = 1)
        var pending by mutableStateOf(false)
        var failure by mutableStateOf<String?>(null)
        var savedCallback: (() -> Unit)? = null
        FormScene(integration, { plugin, _, onSaved ->
            if (plugin == "vsources") { savedCallback = onSaved; pending = true }
            else onSaved()
        }, { pending }, { failure }).use { form ->
            form.advance()
            form.clickConfigure(0)
            form.typeKey("fixture-key")
            form.clickSave()
            form.advance()
            pending = false
            failure = "TMDB rejected this API key. Check the key and try again."
            form.advance()
            val cancel = form.nodes().last { form.text(it) == "Cancel" && it.config.contains(SemanticsActions.OnClick) }
            assertTrue(cancel.config[SemanticsActions.OnClick].action!!.invoke())
            form.advance()
            form.clickConfigure(1)
            form.typeKey("https://fixture.example/list.m3u")
            requireNotNull(savedCallback).invoke()
            form.advance()
            assertTrue(form.nodes().any { form.text(it) == "M3U playlist" }, "the other plugin's form stays open")
            assertTrue(form.textField() != null)
            form.clickSave()
            form.advance()
            assertNull(form.textField(), "the current plugin closes on its own success")
        }
    }

    @Test fun theAddAccountFormDefaultsAdultFilteringOn() {
        val scene = scene()
        try {
            frames(scene)
            val add = nodes(scene).first { text(it) == "Add Xtream account" && it.config.contains(SemanticsActions.OnClick) }
            assertTrue(add.config[SemanticsActions.OnClick].action!!.invoke())
            frames(scene)
            val labels = nodes(scene).map(::text)
            assertTrue(labels.any { it.startsWith("Hide adult / XXX content") }, "the add form carries the adult filter toggle: $labels")
        } finally { scene.close() }
    }
}
