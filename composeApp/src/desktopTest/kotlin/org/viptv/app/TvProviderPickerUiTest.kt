package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.viptv.app.connection.SourceCredentialField
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceProviderChoice
import org.viptv.app.features.settings.RECOMMENDED_PROVIDER_IDS
import org.viptv.app.features.settings.TvSourceIntegrationPage
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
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
        val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            ViptvTheme(true) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                TvSourceIntegrationPage(schema, false, null, {}, { saved = it }, 1f, "Parent")
            } }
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

    private fun clickProvider(scene: ImageComposeScene, label: String) {
        val labelNode = nodes(scene).firstOrNull { text(it) == label }
        val tile = nodes(scene).first { node ->
            node.config.contains(SemanticsActions.OnClick) && (
                text(node).contains(label) ||
                labelNode?.let { node.boundsInRoot.contains(it.boundsInRoot.center) } == true
            )
        }
        assertTrue(tile.config[SemanticsActions.OnClick].action!!.invoke())
    }

    private fun clickAction(scene: ImageComposeScene, label: String) {
        val node = nodes(scene).last { text(it) == label && it.config.contains(SemanticsActions.OnClick) }
        assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
    }

    private fun frames(scene: ImageComposeScene) = repeat(16) { scene.render(it * 16_666_667L).close() }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
}
