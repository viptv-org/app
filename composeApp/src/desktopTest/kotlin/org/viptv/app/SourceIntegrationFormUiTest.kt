package org.viptv.app

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.viptv.app.components.LocalKeyboardInsets
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.settings.*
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
    @Test fun savingShowsBusyOnTheButtonKeepsTheTypedKeyAndShowsTheErrorBesideTheForm() {
        val schema = SourceIntegrationSchema("vsources", "VIPTV Sources", "NeedsConfiguration", true,
            listOf(SourceCredentialField("tmdb_api_key", "TMDB API key", required = true, secret = true)),
            provider_choices = listOf(SourceProviderChoice("provider-1", "Provider 1")))
        var busy by mutableStateOf(false)
        var error by mutableStateOf<String?>(null)
        var saves = 0
        var saved: JsonObject? = null
        val scene = ImageComposeScene(390, 844, Density(1f)) { ViptvTheme {
            SourceIntegrationForm(schema, busy, error, {}, save = { saved = it; saves++; busy = true })
        } }
        try {
            frames(scene)
            val field = nodes(scene).single { it.config.contains(SemanticsActions.SetText) }
            assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("fixture-key")))
            frames(scene, 20)
            val typed = nodes(scene).single { it.config.contains(SemanticsActions.SetText) }
                .config.getOrNull(SemanticsProperties.EditableText)?.text
            assertTrue(!typed.isNullOrEmpty())
            assertTrue(action(scene, "Save").config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(1, saves)
            frames(scene, 32)
            assertTrue(nodes(scene).any { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) == ProgressBarRangeInfo.Indeterminate },
                "the Save button shows the save running")
            assertTrue(nodes(scene).filter { text(it) == "Save" }.any { it.config.contains(SemanticsProperties.Disabled) })
            val failure = "TMDB rejected this API key. Check the key and try again."
            busy = false
            error = failure
            frames(scene, 64)
            assertTrue(nodes(scene).any { text(it) == failure }, "the failure appears beside the form")
            assertEquals(typed, nodes(scene).single { it.config.contains(SemanticsActions.SetText) }
                .config.getOrNull(SemanticsProperties.EditableText)?.text, "the typed key stays in the field")
            assertTrue(action(scene, "Save").config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(2, saves)
            assertEquals("fixture-key", saved?.get("tmdb_api_key")?.jsonPrimitive?.content)
        } finally { scene.close() }
    }
    @Test fun theRemoteShowsAndHidesATypedSecretWithTheButtonNextToItsField() {
        val schema = SourceIntegrationSchema("fixture", "Fixture source", "NeedsConfiguration", true,
            listOf(SourceCredentialField("key", "API key", required = true, secret = true)))
        lateinit var focus: FocusManager
        val scene = ImageComposeScene(1920, 1080, Density(1f)) { ViptvTheme(true) {
            focus = LocalFocusManager.current
            TvSourceIntegrationPage(schema, false, null, {}, {}, 1f)
        } }
        try {
            frames(scene, 20)
            fun field() = nodes(scene).single { it.config.contains(SemanticsActions.SetText) }
            fun focused() = nodes(scene).single { it.config.getOrNull(SemanticsProperties.Focused) == true }
            assertTrue(field().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("fixture-key")))
            frames(scene, 20)
            focus.moveFocus(FocusDirection.Right)
            frames(scene, 20)
            assertEquals("Show", text(focused()))
            assertNotEquals("fixture-key", field().config.getOrNull(SemanticsProperties.EditableText)?.text)
            assertTrue(focused().boundsInRoot.left >= field().boundsInRoot.right, "the button stands next to the field")
            assertTrue(focused().config[SemanticsActions.OnClick].action!!.invoke())
            frames(scene, 20)
            assertEquals("Hide", text(focused()))
            assertEquals("fixture-key", field().config.getOrNull(SemanticsProperties.EditableText)?.text)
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
    @Test fun curatedSelectionAndCategoryLabelsShowWithRecommendedDefaults() {
        val choices = providerChoices()
        val schema = vsourcesSchema(choices, connection_id = "vsources:7")
        var saved: JsonObject? = null
        val scene = ImageComposeScene(390, 1000, Density(1f)) { ViptvTheme {
            SourceIntegrationForm(schema, false, null, {}, save = { saved = it })
        } }
        try {
            frames(scene)
            val labels = nodes(scene).map(::text)
            assertTrue(labels.any { it == "Providers · 6 of 12" }, "curated default is selected: $labels")
            assertTrue(labels.any { it == "Recommended providers are selected by default. Pick up to 12; Anime marks anime-only providers." })
            assertTrue(labels.any { it.startsWith("Reanime ") && "Anime" in it }, "anime-only providers carry the Anime label")
            assertTrue(labels.any { it.startsWith("Vidlink2 ") && "Movies & TV" in it })
            assertTrue(labels.any { it.startsWith("Vidlink2 ") && "Recommended" in it })
            assertTrue(labels.any { it == "Use recommended" })
            val boxes = checkboxes(scene)
            assertEquals(choices.size, boxes.size)
            val checked = choices.filterIndexed { index, _ ->
                boxes[index].config[SemanticsProperties.ToggleableState] == ToggleableState.On
            }.map { it.id }.toSet()
            assertEquals(RECOMMENDED_PROVIDER_IDS.toSet(), checked)
        } finally { scene.close() }
    }

    @Test fun togglingAndSavingProvidersKeepsTheSelectedSetAndUseRecommendedRestoresIt() {
        val choices = providerChoices()
        val schema = vsourcesSchema(choices, connection_id = "vsources:7")
        var saved: JsonObject? = null
        val scene = ImageComposeScene(390, 1000, Density(1f)) { ViptvTheme {
            SourceIntegrationForm(schema, false, null, {}, save = { saved = it })
        } }
        try {
            frames(scene)
            clickCheckbox(scene, choices.indexOfFirst { it.id == "reanime" })
            clickCheckbox(scene, choices.indexOfFirst { it.id == "animekai" })
            frames(scene)
            assertTrue(nodes(scene).any { text(it) == "Providers · 6 of 12" })
            assertTrue(action(scene, "Save").config[SemanticsActions.OnClick].action!!.invoke())
            val expected = RECOMMENDED_PROVIDER_IDS.toSet() - "reanime" + "animekai"
            assertEquals(expected, saved?.get("providers")?.jsonArray?.map { it.jsonPrimitive.content }?.toSet())
            frames(scene)
            assertTrue(action(scene, "Use recommended").config[SemanticsActions.OnClick].action!!.invoke())
            frames(scene)
            assertTrue(nodes(scene).any { text(it) == "Providers · 6 of 12" })
            assertTrue(action(scene, "Save").config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(RECOMMENDED_PROVIDER_IDS.toSet(), saved?.get("providers")?.jsonArray?.map { it.jsonPrimitive.content }?.toSet())
        } finally { scene.close() }
    }

    @Test fun savingWithEveryProviderOffUsesTheRecommendedSetInsteadOfAllProviders() {
        val choices = providerChoices()
        val schema = vsourcesSchema(choices, connection_id = "vsources:7")
        var saved: JsonObject? = null
        val scene = ImageComposeScene(390, 1000, Density(1f)) { ViptvTheme {
            SourceIntegrationForm(schema, false, null, {}, save = { saved = it })
        } }
        try {
            frames(scene)
            RECOMMENDED_PROVIDER_IDS.forEach { id -> clickCheckbox(scene, choices.indexOfFirst { it.id == id }) }
            frames(scene)
            assertTrue(nodes(scene).any { text(it) == "Providers · 0 of 12" })
            assertTrue(nodes(scene).any { text(it) == "No providers selected. Saving uses the recommended set." })
            assertTrue(action(scene, "Save").config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(RECOMMENDED_PROVIDER_IDS.toSet(), saved?.get("providers")?.jsonArray?.map { it.jsonPrimitive.content }?.toSet())
        } finally { scene.close() }
    }

    private fun providerChoices() = listOf(
        "vidlink2", "playimdb", "2dhive", "itachi", "aniwaves", "reanime",
        "animekai", "vidsrcsbs", "cinewave", "acermovies",
    ).map { SourceProviderChoice(it, it.replaceFirstChar { char -> char.uppercase() }) }

    private fun vsourcesSchema(choices: List<SourceProviderChoice>, connection_id: String?) = SourceIntegrationSchema(
        "vsources", "VIPTV Sources", if (connection_id == null) "NeedsConfiguration" else "Ready",
        runtime_enabled = true,
        credential_fields = listOf(SourceCredentialField("tmdb_api_key", "TMDB API key", required = true, secret = true)),
        connection_id = connection_id, provider_choices = choices,
    )

    private fun checkboxes(scene: ImageComposeScene) = nodes(scene).filter {
        it.config.contains(SemanticsProperties.ToggleableState) && it.config.contains(SemanticsActions.OnClick)
    }

    private fun clickCheckbox(scene: ImageComposeScene, index: Int) {
        scene.clickWhenReady(what = "checkbox $index") { checkboxes(scene).getOrNull(index) }
    }

    private fun frames(scene: ImageComposeScene, start: Int = 0) = repeat(16) { scene.render((start + it) * 16_666_667L).close() }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun action(scene: ImageComposeScene, label: String) = nodes(scene).single { text(it) == label && it.config.contains(SemanticsActions.OnClick) }
}
