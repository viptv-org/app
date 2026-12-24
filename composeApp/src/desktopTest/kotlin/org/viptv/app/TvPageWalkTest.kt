package org.viptv.app

import androidx.compose.ui.input.key.Key
import org.junit.Rule
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.Screen
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestTimeout(600)
class TvPageWalkTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Walk(private val scene: TvCornerScene, private val name: String) {
        private val steps = mutableListOf("start ${scene.focusedName()}")

        fun go(keys: String): String {
            keys.filter { it != ' ' }.forEach { key ->
                steps += "$key ${scene.go(KEYS.getValue(key))}"
                assertTrue(scene.focused() != null, "$name loses focus: $steps")
            }
            return scene.focusedName()
        }

        fun toTheEnd(key: Char) = scene.toTheEnd(KEYS.getValue(key)).also { steps += "$key* $it" }

        fun save() {
            val file = System.getenv("VIPTV_TV_WALK_FILE")?.let(::File) ?: return
            file.parentFile.mkdirs()
            file.appendText(steps.joinToString("\n", "== $name\n", "\n"))
        }
    }

    private fun walk(name: String, textScale: Float, start: TvCornerScene.() -> Unit, steps: Walk.() -> Unit) {
        TvCornerScene(deterministicImages, textScale, density = 1f).use { scene ->
            start(scene)
            val walk = Walk(scene, "$name at text $textScale")
            try { walk.steps() } finally { walk.save() }
        }
    }

    private fun home(textScale: Float) = walk("Home", textScale, { open() }) {
        val start = go("")
        assertEquals("Home", go("U"), "Up from the hero reaches the header")
        assertEquals("Home", go("U"), "Up from the header stays there")
        go("D")
        assertEquals(start, go("L L L"), "Down from the header reaches the hero")
        go("R U D L L R R U D L L L")
        go("D U D R R U D R D U D R R U D D")
        toTheEnd('U')
        go("L U L D R R R D U")
        toTheEnd('D')
        toTheEnd('U')
    }

    private fun homeWithoutHero(textScale: Float) =
        walk("Home without a hero", textScale, { open(home = PreviewData.home.copy(hero = null)) }) {
            go("U U D R R U D D U D R R R U U D D")
            toTheEnd('U')
        }

    private fun settings(textScale: Float) = walk("Settings", textScale, { open(Screen.Settings) }) {
        go("L")
        toTheEnd('U')
        val sections = listOf(go("")) + toTheEnd('D')
        toTheEnd('U')
        sections.forEachIndexed { index, section ->
            if (index > 0) assertEquals(section, go("D"))
            if (section in listOf("Switch profile", "Change server", "Sign out")) return@forEachIndexed
            go("ER")
            toTheEnd('D')
            toTheEnd('U')
            repeat(6) { if (go("") !in sections) go("L") }
            repeat(sections.size) { if (go("") != section) go(if (sections.indexOf(go("")) < index) "D" else "U") }
        }
    }

    @Test fun homeAtTextSize1() = home(1f)
    @Test fun homeAtTextSize2() = home(2f)
    @Test fun homeWithoutAHeroAtTextSize1() = homeWithoutHero(1f)
    @Test fun homeWithoutAHeroAtTextSize2() = homeWithoutHero(2f)
    @Test fun settingsAtTextSize1() = settings(1f)
    @Test fun settingsAtTextSize2() = settings(2f)

    private companion object {
        val KEYS = mapOf('U' to Key.DirectionUp, 'D' to Key.DirectionDown, 'L' to Key.DirectionLeft, 'R' to Key.DirectionRight, 'E' to Key.Enter)
    }
}
