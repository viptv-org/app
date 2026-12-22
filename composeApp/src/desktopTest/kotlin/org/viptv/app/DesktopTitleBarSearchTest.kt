package org.viptv.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.features.player.DesktopPlayerKeyHost
import org.viptv.app.features.player.LocalDesktopPlayerKeyHost
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.theme.ViptvTheme
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class DesktopTitleBarSearchTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private fun frames(scene: ImageComposeScene, start: Int = 0) =
        repeat(8) { scene.render((start + it) * 16_666_667L).close() }

    private fun titleBar(screen: Screen, width: Int, host: DesktopPlayerKeyHost,
        navigate: (Screen) -> Unit = {}) = ImageComposeScene(width, 120, Density(1f)) {
        ViptvTheme(pointer = true) {
            CompositionLocalProvider(LocalDesktopPlayerKeyHost provides host) {
                DesktopTitleBar(ApplicationState(screen = screen), mac = true, navigate = navigate, search = {}, menu = {},
                    minimize = {}, maximize = {}, close = {}, dragModifier = Modifier)
            }
        }
    }

    @Test fun searchShortcutFocusesTheWideTitleBarField() {
        val host = DesktopPlayerKeyHost()
        val scene = titleBar(Screen.Home, 1000, host)
        try {
            frames(scene)
            val focus = assertNotNull(host.focusSearch, "the title bar supplies the search focus action")
            focus()
            frames(scene, 8)
            val field = nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.EditableText) != null }
            assertNotNull(field, "the title bar renders a search field")
            assertTrue(field.config.getOrNull(SemanticsProperties.Focused) == true, "the search field takes focus")
        } finally { scene.close() }
    }

    @Test fun searchShortcutOpensSearchFromTheNarrowTitleBar() {
        val host = DesktopPlayerKeyHost()
        var navigated: Screen? = null
        val scene = titleBar(Screen.Home, 420, host, navigate = { navigated = it })
        try {
            frames(scene)
            assertNotNull(host.focusSearch)()
            assertTrue(navigated == Screen.Search)
        } finally { scene.close() }
    }

    @Test fun simpleScreensLeaveTheSearchShortcutUnset() {
        val host = DesktopPlayerKeyHost()
        val scene = titleBar(Screen.Connect, 1000, host)
        try {
            frames(scene)
            assertNull(host.focusSearch)
        } finally { scene.close() }
    }
}
