@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import java.io.File
import kotlin.test.*
import org.junit.Rule
import org.viptv.app.connection.RecoveryKit
import org.viptv.app.features.entry.RecoveryCodesScreen
import org.viptv.app.preview.UiPreview
import org.viptv.app.state.Screen
import org.viptv.app.theme.LocalTvTextScale
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme

class TvPagesTextFitTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun everyScreenHasATvPageHere() {
        val missing = Screen.entries.filter { screen -> screen !in NOT_A_TV_PAGE && TV_PAGES.none { it.screen == screen } }
        assertTrue(missing.isEmpty(), "add a TvPage for $missing to TV_PAGES so its text is checked at TV density")
    }

    @Test fun noTvPageCutsOrClipsItsText() {
        val only = System.getenv("VIPTV_TV_PAGES")?.split(",")?.filter { it.isNotBlank() }?.toSet()?.takeIf { it.isNotEmpty() }
        val failures = TV_PAGES.filter { only == null || it.name in only }.flatMap { page ->
            TV_TEXT_SCALES.flatMap { textScale -> problems(page, textScale).map { "${page.name} at text scale $textScale: $it" } }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", prefix = "${failures.size} cut or clipped TV texts:\n"))
    }

    private fun problems(page: TvPage, textScale: Float): List<String> {
        val scene = ImageComposeScene(1920, 1080, Density(2f)) {
            CompositionLocalProvider(LocalTvTextScale provides textScale) { page.content() }
        }
        try {
            settle(scene)
            capture(scene, "${page.name}-text-$textScale")
            val nodes = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode, emptyList()) }
            return nodes.mapNotNull { (text, ancestors) -> problem(text, ancestors) }.distinct()
        } finally { scene.close() }
    }

    private fun settle(scene: ImageComposeScene) {
        val settleNanos = SETTLE_FRAMES * FRAME_NANOS
        scene.render(0L).close()
        scene.render(FRAME_NANOS).close()
        scene.render(settleNanos / 2).close()
        var time = settleNanos
        var previous = ""
        repeat(MAX_SETTLE_PASSES) { pass ->
            scene.render(time).close()
            val signature = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode, emptyList()) }
                .mapNotNull { (node, _) ->
                    if (!node.config.contains(SemanticsProperties.Text)) null
                    else "${node.label()}@${node.positionInRoot}:${node.size}"
                }
                .joinToString("|")
            if (pass > 0 && signature == previous) return
            previous = signature
            time += FRAME_NANOS
        }
    }

    private fun problem(text: SemanticsNode, ancestors: List<SemanticsNode>): String? {
        if (!text.config.contains(SemanticsProperties.Text) || !text.config.contains(SemanticsActions.GetTextLayoutResult)) return null
        val label = text.label()
        if (label.isBlank() || text.boundsInRoot.height <= 0f || text.boundsInRoot.width <= 0f) return null
        val drawn = Rect(text.positionInRoot.x, text.positionInRoot.y, text.positionInRoot.x + text.size.width, text.positionInRoot.y + text.size.height)
        if (!SCREEN.overlaps(drawn)) return null
        if (ancestors.any { it.scrolls() && !it.boundsInRoot.containsRect(drawn) }) return null
        val layout = text.layout() ?: return null
        val name = "\"${label.replace('\n', ' ').take(48)}\""
        return when {
            !SCREEN.containsRect(drawn) -> "$name runs past the screen edge ($drawn)"
            layout.size.height < layout.multiParagraph.height - 1f -> "$name is cut vertically (${layout.size.height} of ${layout.multiParagraph.height} px)"
            text.boundsInRoot.height < text.size.height - 1f -> "$name is clipped by its container (${text.boundsInRoot.height} of ${text.size.height} px shown)"
            (0 until layout.lineCount).any { layout.getLineRight(it) - layout.getLineLeft(it) > layout.size.width + 1f } ->
                "$name overflows its width (${layout.size.width} px)"
            layout.lineSpacing() > MAX_LINE_SPACING -> "$name sits in a line ${"%.1f".format(layout.lineSpacing())}x its font size"
            else -> null
        }
    }

    private fun TextLayoutResult.lineSpacing(): Float {
        val fontPx = with(layoutInput.density) { layoutInput.style.fontSize.toPx() }
        return multiParagraph.height / lineCount / fontPx
    }

    private fun flatten(node: SemanticsNode, ancestors: List<SemanticsNode>): List<Pair<SemanticsNode, List<SemanticsNode>>> =
        listOf(node to ancestors) + node.children.flatMap { flatten(it, ancestors + node) }

    private fun SemanticsNode.scrolls() = config.contains(SemanticsProperties.VerticalScrollAxisRange) ||
        config.contains(SemanticsProperties.HorizontalScrollAxisRange)

    private fun Rect.containsRect(other: Rect) =
        other.left >= left - 0.5f && other.top >= top - 0.5f && other.right <= right + 0.5f && other.bottom <= bottom + 0.5f

    private fun SemanticsNode.layout(): TextLayoutResult? {
        val results = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.singleOrNull()
    }

    private fun SemanticsNode.label() = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    private fun capture(scene: ImageComposeScene, variant: String) {
        val dir = System.getenv("VIPTV_TV_PAGES_CAPTURE_DIR") ?: return
        File(dir).mkdirs()
        scene.render(SETTLE_FRAMES * FRAME_NANOS).use { image -> image.encodeToData()!!.use { File(dir, "$variant.png").writeBytes(it.bytes) } }
    }

    private class TvPage(val name: String, val screen: Screen, val content: @Composable () -> Unit)

    private companion object {
        val TV_TEXT_SCALES = listOf(1f, 1.3f)
        const val FRAME_NANOS = 16_666_667L
        const val SETTLE_FRAMES = 90
        const val MAX_SETTLE_PASSES = 12
        const val MAX_LINE_SPACING = 1.7f
        val SCREEN = Rect(0f, 0f, 1920f, 1080f)

        val NOT_A_TV_PAGE = setOf(Screen.ContinueWatching, Screen.Downloads)

        fun preview(name: String, screen: Screen, variant: String) =
            TvPage(name, screen) { UiPreview(television = true, screen = screen, tvDetailVariant = variant) }

        val TV_PAGES = listOf(
            preview("signin", Screen.Connect, "Welcome"),
            preview("pairing", Screen.Connect, "Pairing"),
            preview("signed-in", Screen.Connect, "SignedIn"),
            preview("splash", Screen.Connect, "Splash"),
            TvPage("recovery-codes", Screen.RecoveryCodes) {
                ViptvTheme(television = true) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    RecoveryCodesScreen(RecoveryKit(listOf("K7QX-2M9D-WF4R-8HTN"), recovered = false), busy = false, error = null,
                        proceed = {}, signIn = {}, television = true)
                } }
            },
            preview("profiles", Screen.Profiles, "Profiles"),
            preview("profiles-locked", Screen.Profiles, "Locked"),
            preview("pin", Screen.ProfilePin, "Pin"),
            preview("profile-edit", Screen.ProfileEdit, "ProfileEdit"),
            preview("home", Screen.Home, "Home"),
            preview("home-loading", Screen.Home, "Loading"),
            preview("discover", Screen.Discover, "Movies"),
            preview("browse-movies", Screen.Movies, "Movies"),
            preview("browse-series", Screen.Series, "Series"),
            preview("browse-anime", Screen.Anime, "Series"),
            preview("browse-empty", Screen.Movies, "Empty"),
            preview("calendar", Screen.Calendar, "Calendar"),
            preview("search", Screen.Search, "Search"),
            preview("title-movie", Screen.Details, "Movie"),
            preview("title-series", Screen.Details, "Series"),
            preview("title-seasons", Screen.Details, "SeriesSeasons"),
            preview("sources", Screen.Sources, "Sources"),
            preview("sources-loading", Screen.Sources, "Loading"),
            preview("sources-empty", Screen.Sources, "Empty"),
            preview("player", Screen.Player, "Playing"),
            preview("player-tracks", Screen.Player, "Tracks"),
            preview("player-skip", Screen.Player, "Skip"),
            preview("player-scrub", Screen.Player, "Scrub"),
            preview("player-error", Screen.Player, "Error"),
            preview("live", Screen.Live, "Live"),
            preview("library", Screen.Library, "Library"),
            preview("library-empty", Screen.Library, "Empty"),
            preview("history", Screen.History, "History"),
            preview("settings-playback", Screen.Settings, "Playback"),
            preview("settings-subs", Screen.Settings, "Subs"),
            preview("settings-display", Screen.Settings, "Display"),
            preview("settings-addons", Screen.Settings, "Addons"),
            preview("settings-sources", Screen.Settings, "Sources"),
            preview("settings-parental", Screen.Settings, "Parental"),
            preview("settings-account", Screen.Settings, "Account"),
            preview("settings-signout", Screen.Settings, "SignOut"),
            preview("settings-about", Screen.Settings, "About"),
        )
    }
}
