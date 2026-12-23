package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.viptv.app.connection.SourceCredentialField
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceProviderChoice
import org.viptv.app.features.settings.RECOMMENDED_PROVIDER_IDS
import org.viptv.app.features.settings.TvSourceIntegrationPage
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class TvProviderPickerUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val choices = listOf(
        "vidlink2" to "VidLink", "playimdb" to "PlayIMDb", "2dhive" to "2Dhive",
        "itachi" to "Itachi", "aniwaves" to "AniWaves", "reanime" to "ReAnime",
        "animekai" to "AnimeKai", "vidsrcsbs" to "VidSrcSbs", "cinewave" to "CineWave",
        "acermovies" to "AcerMovies",
    ).map { (id, label) -> SourceProviderChoice(id, label) }
    private val schema = SourceIntegrationSchema(
        "vsources", "VIPTV Sources", "Ready", runtime_enabled = true,
        credential_fields = listOf(SourceCredentialField("tmdb_api_key", "TMDB API key", required = true, secret = true)),
        connection_id = "vsources:7", provider_choices = choices,
    )

    @Test fun tvProviderPickerLabelsCategoriesDefaultsToRecommendedAndPersistsToggles() {
        var saved: JsonObject? = null
        val surface = Surfaces.tv
        val scene = surface.scene(deterministicImages) {
            surface.Themed {
                TvSourceIntegrationPage(schema, false, null, {}, { saved = it }, surface.widthDp / 1920f, "Parent")
            }
        }
        try {
            frames(scene)
            val labels = nodes(scene).map(::text)
            assertTrue(labels.any { it == "Providers" }, "the picker heading shows: $labels")
            assertTrue(labels.any { it == "6 of 12" }, "the curated default is selected: $labels")
            assertTrue(labels.any { Regex("""\bAnime\b""").containsMatchIn(it) }, "anime-only providers show the Anime label: $labels")
            assertTrue(labels.any { it.contains("Movies & TV") })
            assertTrue(labels.any { Regex("""\bRecommended\b""").containsMatchIn(it) })
            assertTrue(labels.any { it == "Use recommended" })
            assertTrue(labels.any { it.contains("Recommended providers are selected by default") })

            clickProvider(scene, "ReAnime")
            clickProvider(scene, "AnimeKai")
            frames(scene)
            assertTrue(nodes(scene).any { text(it) == "6 of 12" })
            clickAction(scene, "Save")
            val expected = RECOMMENDED_PROVIDER_IDS.toSet() - "reanime" + "animekai"
            assertEquals(expected, saved?.get("providers")?.jsonArray?.map { it.jsonPrimitive.content }?.toSet())
            frames(scene)

            clickAction(scene, "Use recommended")
            frames(scene)
            assertTrue(nodes(scene).any { text(it) == "6 of 12" })
            clickAction(scene, "Save")
            assertEquals(RECOMMENDED_PROVIDER_IDS.toSet(), saved?.get("providers")?.jsonArray?.map { it.jsonPrimitive.content }?.toSet())
        } finally { scene.close() }
    }

    @Test fun tvSavingShowsBusyKeepsTheTypedKeyAndShowsTheErrorBesideTheForm() {
        val keyed = schema.copy(provider_choices = emptyList())
        var busy by mutableStateOf(false)
        var error by mutableStateOf<String?>(null)
        var saves = 0
        var saved: JsonObject? = null
        val surface = Surfaces.tv
        val scene = surface.scene(deterministicImages) {
            surface.Themed {
                TvSourceIntegrationPage(keyed, busy, error, {}, { saved = it; saves++; busy = true }, surface.widthDp / 1920f, "Parent")
            }
        }
        try {
            frames(scene)
            val field = nodes(scene).single { it.config.contains(SemanticsActions.SetText) }
            field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("fixture-key"))
            frames(scene)
            val typed = nodes(scene).single { it.config.contains(SemanticsActions.SetText) }
                .config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
            assertTrue(typed.isNotEmpty())
            clickAction(scene, "Save")
            assertEquals(1, saves)
            frames(scene)
            assertTrue(nodes(scene).any { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) == ProgressBarRangeInfo.Indeterminate },
                "the Save action shows the save running")
            val failure = "TMDB rejected this API key. Check the key and try again."
            busy = false
            error = failure
            frames(scene)
            assertTrue(nodes(scene).any { text(it) == "Nothing was saved. $failure" }, "the failure appears beside the form")
            assertEquals(typed, nodes(scene).single { it.config.contains(SemanticsActions.SetText) }
                .config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty(), "the typed key stays in the field")
            clickAction(scene, "Save")
            assertEquals(2, saves)
            assertEquals("fixture-key", saved?.get("tmdb_api_key")?.jsonPrimitive?.content)
        } finally { scene.close() }
    }

    private fun clickProvider(scene: ImageComposeScene, label: String) {
        scene.clickWhenReady(what = "provider '$label'") {
            val labelNode = nodes(scene).firstOrNull { text(it) == label }
            nodes(scene).firstOrNull { node ->
                node.config.contains(SemanticsActions.OnClick) && (
                    text(node).contains(label) ||
                    labelNode?.let { node.boundsInRoot.contains(it.boundsInRoot.center) } == true
                )
            }
        }
    }

    private fun clickAction(scene: ImageComposeScene, label: String) {
        scene.clickWhenReady(what = "a clickable '$label'") {
            nodes(scene).lastOrNull { text(it) == label && it.config.contains(SemanticsActions.OnClick) }
        }
    }

    private fun frames(scene: ImageComposeScene) = repeat(16) { scene.render(it * 16_666_667L).close() }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
}
