package org.viptv.app

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.CompositionLocalProvider
import org.viptv.app.components.LocalKeyboardInsets
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.settings.SourceIntegrationForm
import org.viptv.app.features.settings.initialProviders
import org.viptv.app.features.settings.savedSummary
import org.viptv.app.theme.ViptvTheme
import java.io.File
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class SourceIntegrationFormUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    @Test fun credentialFormKeepsCancelAndSaveVisibleAboveKeyboardWithScrollableProviderChoices() {
        val schema = SourceIntegrationSchema("fixture", "Fixture source", "NeedsConfiguration", true,
            listOf(SourceCredentialField("key", "API key", required = true, secret = true)),
            provider_choices = (1..20).map { SourceProviderChoice("provider-$it", "Provider $it") })
        var saved: JsonObject? = null
        val scene = ImageComposeScene(390, 844, Density(1f)) { ViptvTheme {
            CompositionLocalProvider(LocalKeyboardInsets provides WindowInsets(bottom = 320)) {
                SourceIntegrationForm(schema, false, null, {}, save = { saved = it })
            }
        } }
        try {
            frames(scene)
            for (label in listOf("Cancel", "Save")) {
                val bounds = action(scene, label).boundsInRoot
                assertTrue(bounds.top >= 0f && bounds.bottom <= 524f, "$label hidden below keyboard: $bounds")
            }
            assertTrue(nodes(scene).any { it.config.contains(SemanticsActions.ScrollBy) })
            val field = nodes(scene).single { it.config.contains(SemanticsActions.SetText) }
            assertTrue(field.config.contains(SemanticsProperties.Password))
            assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("fixture-only")))
            frames(scene, 20)
            System.getenv("VIPTV_INTEGRATION_CAPTURE_DIR")?.let { path ->
                File(path).mkdirs(); scene.render(4_000_000_000L).use { image -> image.encodeToData()!!.use { File(path, "source-form-keyboard.png").writeBytes(it.bytes) } }
            }
            assertTrue(action(scene, "Save").config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals("fixture-only", saved?.get("key")?.jsonPrimitive?.content)
            assertEquals(emptyList(), saved?.get("providers")?.jsonArray?.toList())
        } finally { scene.close() }
    }
    @Test fun savedConfigurationShowsSavedProvidersAndKeepsTheKeyWhenLeftBlank() {
        val schema = SourceIntegrationSchema("vsources", "VIPTV Sources", "Ready", true,
            listOf(SourceCredentialField("tmdb_api_key", "TMDB API key", required = true, secret = true)),
            connection_id = "vsources:7", provider_choices = (1..20).map { SourceProviderChoice("provider-$it", "Provider $it") },
            saved_provider_count = 2, saved_providers = listOf("provider-3", "provider-1"))
        var saved: JsonObject? = null
        val scene = ImageComposeScene(390, 844, Density(1f)) { ViptvTheme {
            SourceIntegrationForm(schema, false, null, {}, save = { saved = it })
        } }
        try {
            frames(scene)
            assertTrue(nodes(scene).any { text(it) == "TMDB key saved · 2 providers" })
            assertTrue(nodes(scene).any { text(it) == "Providers · 2 of 12" })
            assertTrue(action(scene, "Save").config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(null, saved?.get("tmdb_api_key"))
            assertEquals(listOf("provider-1", "provider-3"), saved?.get("providers")?.jsonArray?.map { it.jsonPrimitive.content })
        } finally { scene.close() }
    }
    @Test fun defaultSelectionLargerThanTheLimitStartsWithNothingTicked() {
        val schema = SourceIntegrationSchema("vsources", "VIPTV Sources", "Ready", true, connection_id = "vsources:7",
            provider_choices = (1..20).map { SourceProviderChoice("provider-$it", "Provider $it") },
            saved_provider_count = 20, saved_providers = (1..20).map { "provider-$it" })
        assertEquals(emptySet(), schema.initialProviders())
        assertEquals("Settings saved · 20 providers", schema.savedSummary())
    }
    private fun frames(scene: ImageComposeScene, start: Int = 0) = repeat(16) { scene.render((start + it) * 16_666_667L).close() }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun action(scene: ImageComposeScene, label: String) = nodes(scene).single { text(it) == label && it.config.contains(SemanticsActions.OnClick) }
}
