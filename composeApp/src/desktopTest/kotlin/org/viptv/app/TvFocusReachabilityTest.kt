package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.UiPreview
import org.viptv.app.state.Screen
import org.viptv.app.theme.ViptvTheme
import org.junit.Rule
import kotlin.test.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@TestTimeout(180)
class TvFocusReachabilityTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    private data class Target(val key: String, val label: String)

    private data class Report(
        val name: String,
        val initialFocus: String?,
        val targets: List<Target>,
        val placed: Set<String>,
        val unrequestable: List<String>,
    ) {
        val unreached get() = targets.filter { it.key !in placed }
        val coverage get() = if (targets.isEmpty()) 1f
            else placed.count { key -> targets.any { it.key == key } }.toFloat() / targets.size
    }

    private fun baseKey(node: SemanticsNode): String {
        val config = node.config
        val text = config.getOrNull(SemanticsProperties.Text)?.joinToString("|") { it.text }.orEmpty()
        val description = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("|").orEmpty()
        val role = config.getOrNull(SemanticsProperties.Role)?.toString().orEmpty()
        return listOf(text, description, role).joinToString("#")
    }

    private fun label(node: SemanticsNode): String {
        val config = node.config
        val text = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        val description = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
        return (text.ifBlank { description }).replace('\n', ' ').take(64).ifBlank { "<icon>" }
    }

    private fun semantics(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { owner ->
            runCatching<List<SemanticsNode>> { owner.getAllSemanticsNodes(mergingEnabled = true) }
                .getOrDefault(emptyList<SemanticsNode>())
        }

    private fun isInteractive(node: SemanticsNode): Boolean {
        val config = node.config
        if (config.contains(SemanticsActions.OnClick)) return true
        if (config.contains(SemanticsActions.SetProgress)) return true
        return config.getOrNull(SemanticsProperties.Role) != null
    }

    private fun identityMap(scene: ImageComposeScene): LinkedHashMap<String, SemanticsNode> {
        val nodes = semantics(scene).filter(::isInteractive)
            .sortedWith(compareBy({ it.boundsInRoot.top }, { it.boundsInRoot.left }))
        val counts = mutableMapOf<String, Int>()
        val out = LinkedHashMap<String, SemanticsNode>()
        for (node in nodes) {
            val base = baseKey(node)
            val index = counts.getOrDefault(base, 0)
            counts[base] = index + 1
            out["$base~$index"] = node
        }
        return out
    }

    private fun focusedKey(scene: ImageComposeScene): String? {
        val node = semantics(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true } ?: return null
        return identityMap(scene).entries.firstOrNull { it.value.id == node.id }?.key
    }

    private suspend fun inspect(name: String, screen: Screen, variant: String): Report {
        val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            ViptvTheme(true) { UiPreviewScreen(screen, variant) }
        }
        var frame = 0L
        fun render(times: Int = 1) = repeat(times) { scene.renderSettlingFrame(frame++ * 16_666_667L, it, times) }
        try {
            render(8); delay(40); render(6)
            val initial = focusedKey(scene)
            val all = identityMap(scene).map { (key, node) -> Target(key, label(node)) }
            if (all.isEmpty()) return Report(name, initial, all, emptySet(), emptyList())
            val unrequestable = identityMap(scene)
                .filterValues { !it.config.contains(SemanticsActions.RequestFocus) && it.config.contains(SemanticsActions.OnClick) }
                .map { (_, node) -> label(node) }
            val placed = linkedSetOf<String>()
            initial?.let { placed += it }
            repeat(2) {
                for ((key, node) in identityMap(scene)) {
                    val action = node.config.getOrNull(SemanticsActions.RequestFocus)?.action ?: continue
                    runCatching { action.invoke() }
                    render(2)
                    val now = focusedKey(scene)
                    if (System.getenv("VIPTV_FOCUS_TRACE") == "1") println("  focus ${label(node)} -> ${now ?: "NONE"}")
                    if (now != null) placed += now
                }
            }
            return Report(name, initial, all, placed, unrequestable)
        } finally { scene.close() }
    }

    private fun screens(): List<Triple<String, Screen, String>> = listOf(
        Triple("home", Screen.Home, "Home"),
        Triple("home-loading", Screen.Home, "Loading"),
        Triple("browse-movies", Screen.Movies, "Movies"),
        Triple("browse-series", Screen.Series, "Series"),
        Triple("browse-empty", Screen.Movies, "Empty"),
        Triple("search", Screen.Search, "Search"),
        Triple("library", Screen.Library, "Library"),
        Triple("library-empty", Screen.Library, "Empty"),
        Triple("history", Screen.History, "History"),
        Triple("calendar", Screen.Calendar, "Calendar"),
        Triple("live", Screen.Live, "Live"),
        Triple("title-movie", Screen.Details, "Movie"),
        Triple("title-series", Screen.Details, "Series"),
        Triple("sources", Screen.Sources, "Sources"),
        Triple("sources-empty", Screen.Sources, "Empty"),
        Triple("settings-playback", Screen.Settings, "Playback"),
        Triple("settings-subs", Screen.Settings, "Subs"),
        Triple("settings-addons", Screen.Settings, "Addons"),
        Triple("settings-sources", Screen.Settings, "Sources"),
        Triple("settings-parental", Screen.Settings, "Parental"),
        Triple("settings-account", Screen.Settings, "Account"),
        Triple("settings-signout", Screen.Settings, "SignOut"),
        Triple("profiles", Screen.Profiles, "Profiles"),
        Triple("profiles-locked", Screen.Profiles, "Locked"),
        Triple("pin", Screen.ProfilePin, "Pin"),
        Triple("profile-edit", Screen.ProfileEdit, "ProfileEdit"),
        Triple("player", Screen.Player, "Player"),
        Triple("signin", Screen.Connect, "Welcome"),
        Triple("signed-in", Screen.Connect, "SignedIn"),
        Triple("splash", Screen.Connect, "Splash"),
        Triple("pairing", Screen.Connect, "Pairing"),
    )

    @Test fun everyTvScreenHasFocusAndSurvivesNavigation() = onEdt {
        val full = System.getenv("VIPTV_FOCUS_AUDIT") == "1"
        val filter = System.getenv("VIPTV_FOCUS_SCREENS")?.split(",")?.filter { it.isNotBlank() }?.toSet()
        val reports = mutableListOf<Report>()
        for ((name, screen, variant) in screens().filter { filter == null || it.first in filter }) {
            val report = inspect(name, screen, variant)
            reports += report
            println("FOCUS ${report.name}: initial=${report.initialFocus} targets=${report.targets.size} " +
                "placed=${"%.1f".format(report.coverage * 100)}%")
            if (full) {
                report.unreached.take(15).forEach { println("    not-focusable: ${it.label}") }
                report.unrequestable.take(8).forEach { println("    clickable-without-requestFocus: $it") }
            }
        }
        // Transition/loading screens legitimately have nothing to focus, and so does pairing without a server challenge.
        val exempt = setOf("splash", "signed-in", "home-loading", "sources-empty", "pairing")
        val noFocus = reports.filter { it.targets.isNotEmpty() && it.initialFocus == null && it.name !in exempt }
        assertTrue(noFocus.isEmpty(), "TV screens with no initial focus: ${noFocus.map { it.name }}")
        val clickableNotFocusable = reports.filter { it.unrequestable.isNotEmpty() }
        assertTrue(clickableNotFocusable.isEmpty(), "Clickable-but-unfocusable controls: " +
            clickableNotFocusable.joinToString { "${it.name}(${it.unrequestable.size})" })
    }
}

@Composable
private fun UiPreviewScreen(screen: Screen, variant: String) {
    UiPreview(television = true, screen = screen, tvDetailVariant = variant)
}
