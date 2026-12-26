package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.viptv.app.features.home.HomeScreen
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class HomeHeroButtonsLineUpTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val cards = listOf("Harbour Lights", "Paper Tides", "The Glass Orchard", "Low Water", "Signal Hill Road", "Copper Sky").mapIndexed { index, title ->
        Card(MediaIdentity("m$index", "movie", emptyList()), provider_id = "fixture", title = title, badges = emptyList(),
            poster = "$ART/poster-$index.png", landscape = "$ART/wide-$index.png", description = "A lighthouse keeper finds a second set of footprints.")
    }
    private val home = HomeSnapshot(Scope("server", "owner", "12", 1), 1, featured = cards.take(1), complete = true,
        rows = listOf(HomeRow(id = "new", title = "New this week", provider_id = "fixture", state = RowState.READY, cards = cards)))

    @Test fun playMoreInfoAndAddShareOneCentreLine() {
        val crooked = listOf(Surfaces.desktop1280, Surfaces.web).mapNotNull { surface ->
            val scene = surface.scene(images) { surface.Themed {
                HomeScreen(home, false, {}, {}, desktopChrome = surface.desktop, browser = surface.browser, heroRotates = false)
            } }
            try {
                fun centre(name: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }.filter { node ->
                    node.config.contains(SemanticsActions.OnClick) && (node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == name } ||
                        name in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty())
                }.minOfOrNull { it.positionInRoot.y + it.size.height / 2f }
                var frame = scene.renderUntil(what = "the buttons on $surface") { buttons.all { centre(it) != null } }
                repeat(40) { scene.renderFrame(frame++ * FRAME_NANOS) }
                scene.capture("VIPTV_HERO_RENDERS", surface, "hero-buttons", frame * FRAME_NANOS)
                val centres = buttons.associateWith { centre(it)!! / surface.density }
                "$surface: $centres".takeIf { centres.values.max() - centres.values.min() > 0.5f }
            } finally { scene.close() }
        }
        assertTrue(crooked.isEmpty(), crooked.joinToString("\n", prefix = "\n"))
    }

    private companion object {
        const val ART = "https://images.example"
        val buttons = listOf("Play", "More info", "Add to My List")
    }
}
