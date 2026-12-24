package org.viptv.app

import java.io.File
import kotlin.test.*

class PanelBackScanTest {
    private val sources = File("src").listFiles { dir -> dir.name.endsWith("Main") }.orEmpty().flatMap { root ->
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.map { it.relativeTo(root).invariantSeparatorsPath.substringAfter("org/viptv/app/") to it.readText() }
    }

    private val backKeyReaders = mapOf(
        "components/SystemBack.kt" to "the shared rule itself",
        "components/KeyboardSpace.kt" to "hides the keyboard first in a sheet whose window closes itself",
        "features/live/LiveSurf.kt" to "clears a half-typed channel number; no panel is open",
        "features/player/TvPlayerScreen.kt" to "leaves Back to the player's own order",
    )

    private val escapeReaders = mapOf(
        "components/SystemBack.kt" to "the shared rule itself",
        "components/KeyboardSpace.kt" to "hides the keyboard first in a sheet whose window closes itself",
        "features/entry/TvPinScreen.kt" to "a page: leaves the PIN",
        "features/live/LiveSurf.kt" to "clears a half-typed channel number; no panel is open",
        "features/player/DesktopPlayerShortcuts.kt" to "names the player's own Back",
        "features/player/PlayerScreen.kt" to "the player's own order, off while the source drawer is open",
        "features/player/TvPlayerScreen.kt" to "the player's own order",
        "features/settings/NewRecoveryCodeScreen.kt" to "a page: leaves the new codes",
        "features/settings/SettingsRoute.kt" to "a page: a section goes up one level",
        "DesktopTitleBar.kt" to "clears the search field",
    )

    private val pageScrims = mapOf(
        "features/sources/SourcesScreen.kt" to "the source drawer is a page: the controller's Back leaves it",
    )

    @Test fun noPanelListensForTheBackKeyItself() {
        assertTrue(sources.size > 200, "run from the composeApp module, found ${sources.size} files")
        assertReaders("Key.Back", backKeyReaders)
        assertReaders("Key.Escape", escapeReaders)
    }

    private fun assertReaders(key: String, allowed: Map<String, String>) {
        val readers = sources.filter { (_, text) -> Regex("\\b${Regex.escape(key)}\\b").containsMatchIn(text) }.map { it.first }.toSet()
        assertEquals(emptySet(), readers - allowed.keys,
            "a listener for $key misses the back swipe, browser Back and any Back without focus: close the panel with Modifier.closesOnBack")
        assertEquals(emptySet(), allowed.keys - readers, "drop files that no longer read $key from this list")
    }

    @Test fun everyWindowOpensThroughTheSharedWrappers() {
        val raw = Regex("""(?<![A-Za-z.])(Popup|Dialog|DropdownMenu|ModalBottomSheet|BasicAlertDialog|ExposedDropdownMenu)\s*\(""")
        val found = sources.filter { (_, text) -> raw.containsMatchIn(text) }.map { it.first }
        assertEquals(listOf("components/UserInput.kt"), found,
            "open windows with InputPopup, InputMenu, InputDialog or DrawerPopup: they close on every kind of Back")
    }

    @Test fun everyAlertDialogIsTheSharedOne() {
        val calls = sources.filter { (path, text) -> path != "components/UserInput.kt" && Regex("""(?<![A-Za-z0-9_.])AlertDialog\(""").containsMatchIn(text) }
        assertTrue(calls.size > 20, "found ${calls.size} files")
        val material = sources.filter { (path, text) -> path != "components/UserInput.kt" && "androidx.compose.material3.AlertDialog" in text } +
            calls.filter { (path, text) -> !path.startsWith("components/") && "import org.viptv.app.components.AlertDialog\n" !in text }
        assertEquals(emptyList(), material.map { it.first }.distinct(),
            "import org.viptv.app.components.AlertDialog: an update that finishes downloading waits for it")
    }

    @Test fun everyPanelWithADismissScrimClosesOnBack() {
        val scrim = Regex("""(?<!fun Modifier)\.dismissScrim\(|background\((RemoteScrim|Color\.Black\.copy\([^)]*\))\)[^\n]*lickable""")
        val closes = Regex("""\bclosesOnBack\b|\bAboveKeyboard\(dismiss = |\b(InputPopup|InputDialog|DrawerPopup)\(""")
        val panels = sources.flatMap { (path, text) -> functions(text).filter { scrim.containsMatchIn(it) }.map { path to it } }
        assertTrue(panels.size >= 9, "scrim scan found ${panels.map { it.first }}")
        val missing = panels.filterNot { (path, body) -> path in pageScrims || closes.containsMatchIn(body) }.map { it.first }
        assertEquals(emptyList(), missing, "a panel the user can tap away must also close on Back: add Modifier.closesOnBack")
    }

    private fun functions(text: String) = text.split(Regex("""(?m)^(?=(?:@|internal |private |public )*(?:@\w+ )*(?:internal |private )?fun )"""))
}
