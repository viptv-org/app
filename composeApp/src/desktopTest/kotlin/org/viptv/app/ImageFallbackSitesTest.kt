package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.viptv.app.cast.CastArt
import org.viptv.app.cast.CastTarget
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ViptvClientIdentity
import org.viptv.app.features.entry.AvatarPickerLayout
import org.viptv.app.features.entry.AvatarPickerMetrics
import org.viptv.app.features.entry.AvatarTile
import org.viptv.app.features.entry.ProfileAvatar
import org.viptv.app.features.home.TvCatalogCard
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.LiveChannelLogo
import org.viptv.app.features.live.LiveChannelRow
import org.viptv.app.features.live.LiveGuideLogo
import org.viptv.app.features.live.LivePreview
import org.viptv.app.features.live.LivePanelLayout
import org.viptv.app.features.live.LiveProgram
import org.viptv.app.features.live.LiveSurfChannel
import org.viptv.app.features.live.LiveGuideChannelCell
import org.viptv.app.features.live.LiveGuideMark
import org.viptv.app.features.live.liveChannelMonogram
import org.viptv.app.features.search.TvSearchChannel
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
@TestTimeout(120)
class ImageFallbackSitesTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val dead = "https://images.example/dead.png"
    private val avatars = "https://avatars.example"

    private fun card(title: String, logo: String? = null, landscape: String? = null) =
        Card(MediaIdentity("id-$title", "movie", emptyList()), provider_id = "fixture", title = title, badges = emptyList(),
            logo = logo, landscape = landscape)

    private fun channel(logo: String?) = LiveChannel(card("Harbour News", logo = logo), number = "104")
    private fun surf(logo: String?) = LiveSurfChannel(
        org.viptv.engine.wire.LiveChannel("ch-104", "fixture", card("Harbour News", logo = logo)), 104)

    private class Site(val name: String, val television: Boolean, val fallbackText: List<String>,
        val draw: @Composable (String?) -> Unit)

    private val monogram = liveChannelMonogram("Harbour News") ?: "TV"

    private val sites = listOf(
        Site("TV landscape card caption", true, emptyList()) { logo ->
            TvCatalogCard(card("Northern Lights", logo = logo), 1f, portrait = false, focused = {}, open = {})
        },
        Site("live guide logo", false, listOf(monogram)) { logo -> LiveGuideLogo(channel(logo)) },
        Site("TV channel banner logo", true, listOf(monogram)) { logo ->
            LiveChannelLogo(surf(logo), 150.dp, 96.dp, 12.dp, 12.dp, androidx.compose.ui.unit.TextUnit(26f, androidx.compose.ui.unit.TextUnitType.Sp))
        },
        Site("phone guide channel cell", false, listOf(monogram, "Harbour News")) { logo ->
            LiveGuideChannelCell(channel(logo), LiveGuideMark.None, width = 140.dp, compact = true, onClick = {})
        },
        Site("live channel row", false, listOfNotNull(liveChannelMonogram("Harbour News"))) { logo ->
            LiveChannelRow(channel(null).copy(card = card("Harbour News", landscape = logo)), now = null, watch = {}, favourite = null)
        },
        Site("live preview, desktop", false, listOf(monogram)) { logo ->
            Box(Modifier.width(1000.dp)) {
                val program = LiveProgram("p", "Evening Bulletin", 0, 60, artwork = logo)
                LivePreview(channel(null).copy(programs = listOf(program)), program, 0, watch = {}, favourite = null)
            }
        },
        Site("live preview, desktop logo", false, listOf(monogram)) { logo ->
            Box(Modifier.width(1000.dp)) { LivePreview(channel(logo), null, null, watch = {}, favourite = null) }
        },
        Site("live panel, phone", false, listOf(monogram)) { logo ->
            Box(Modifier.width(390.dp)) {
                val program = LiveProgram("p", "Evening Bulletin", 0, 60, artwork = logo)
                LivePreview(channel(null).copy(programs = listOf(program)), program, 0, watch = {}, favourite = null, layout = LivePanelLayout.Stacked)
            }
        },
        Site("cast art", false, listOf("N")) { art -> CastArt(CastTarget(card("Northern Lights", landscape = art)), 64.dp, 8.dp) },
        Site("TV search channel", true, listOf("Harbour News", "Harbour News")) { logo ->
            TvSearchChannel(card("Harbour News", logo = logo), 1f, open = {})
        },
        Site("profile avatar", false, listOf("R")) { avatar ->
            ProfileAvatar(Profile("p1", "Robin", avatar?.let { "$avatars/robin.png" }), 96.dp, 16.dp)
        },
        Site("avatar picker tile", false, listOf("Harbour 3")) { uri ->
            AvatarTile(uri, "Harbour 3", marked = false, enabled = true, size = 120.dp,
                metrics = AvatarPickerMetrics.of(AvatarPickerLayout.Desktop, 1280.dp), modifier = Modifier) {}
        },
    )

    private class Shot(val pixels: IntArray, val texts: List<String>)

    private fun shot(television: Boolean, content: @Composable () -> Unit): Shot {
        val scene = ImageComposeScene(1280, 720, Density(1f)) {
            ViptvTheme(television) { Box(Modifier.fillMaxSize().background(Palette.background)) { content() } }
        }
        try {
            var image = scene.render(0)
            for (frame in 1..30) { image.close(); image = scene.render(frame * 16_666_667L) }
            val pixels = image.use { it.toComposeImageBitmap().toPixelMap().buffer.copyOf() }
            val texts = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
                .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
            return Shot(pixels, texts)
        } finally {
            scene.close()
        }
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    @Test fun everySiteDrawsItsFallbackUntilTheImageSucceeds() {
        ViptvClientIdentity.registerServer(avatars)
        val failures = sites.mapNotNull { site ->
            val missing = shot(site.television) { site.draw(null) }
            val failed = shot(site.television) { site.draw(dead) }
            val absent = site.fallbackText.groupingBy { it }.eachCount().filter { (text, count) -> failed.texts.count { it == text } < count }
            when {
                absent.isNotEmpty() -> "${site.name}: a failed image hides ${absent.keys}"
                !failed.pixels.contentEquals(missing.pixels) -> "${site.name}: a failed image draws differently from a missing one"
                else -> null
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun scanFindsNoFallbackGatedOnTheUrlAlone() {
        val root = java.io.File("src/commonMain/kotlin")
        val gated = Regex("""(?:if \([\w.?]+ != null\)|[\w.?]+ != null ->)\s*AsyncImage\(""")
        val logoGate = Regex("""\.logo == null\)""")
        val withoutFallback = setOf("DownloadsScreen.kt", "CalendarRow.kt", "PlayerScreen.kt", "TvPlayerScreen.kt")
        val hits = root.walkTopDown().filter { it.extension == "kt" && it.name !in withoutFallback }.flatMap { file ->
            file.readLines().withIndex().filter { (_, line) -> gated.containsMatchIn(line) || logoGate.containsMatchIn(line) }
                .map { (index, line) -> "${file.name}:${index + 1}: ${line.trim()}" }
        }.toList()
        assertContentEquals(emptyList(), hits,
            "draw a fallback until the image succeeds (ImageWithFallback or rememberFallbackImage), not only when the URL is missing")
    }
}
