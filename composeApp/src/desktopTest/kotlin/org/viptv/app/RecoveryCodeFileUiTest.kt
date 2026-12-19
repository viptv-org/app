package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.components.LocalTextFileSaver
import org.viptv.app.components.TextFileSaver
import org.viptv.app.connection.RecoveryKit
import org.viptv.app.features.entry.RecoveryCodesScreen
import org.viptv.app.features.settings.NewRecoveryCodeScreen
import org.viptv.app.state.NewRecoveryCode
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class RecoveryCodeFileUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Saver : TextFileSaver {
        val files = mutableListOf<Pair<String, String>>()
        var finish: (() -> Unit)? = null
        override fun save(name: String, text: String, finished: () -> Unit) { files += name to text; finish = finished }
    }

    private val kit = RecoveryKit(listOf("K7QX-2M9D-WF4R-8HTN"), recovered = false)

    @Test fun theNewRecoveryCodePageSavesTheCodeAndServerAddressAsAFile() {
        val saver = Saver()
        render(saver, 1280) { NewRecoveryCodeScreen(NewRecoveryCode(kit), compact = false, savedChanged = {}, done = {}, server = "https://tv.example/") }.use { ui ->
            ui.click("Save as file")
            assertEquals(listOf("viptv-recovery-code.txt" to "K7QX-2M9D-WF4R-8HTN\nhttps://tv.example\n"), saver.files)
            assertTrue(ui.disabled("Save as file"), "the button shows the save is under way in the same frame")
            ui.click("Save as file", expectClick = false)
            assertEquals(1, saver.files.size, "a second press while the save runs does nothing")
            saver.finish!!.invoke(); ui.frames()
            assertFalse(ui.disabled("Save as file"))
        }
    }

    @Test fun setupRecoveryCodeOffersSaveAsFileOnPhoneAndDesktop() {
        listOf(390, 1280).forEach { width ->
            val saver = Saver()
            render(saver, width) { RecoveryCodesScreen(kit, busy = false, error = null, proceed = {}, signIn = {}, server = "https://tv.example") }.use { ui ->
                ui.click("Save as file")
                assertEquals("K7QX-2M9D-WF4R-8HTN\nhttps://tv.example\n", saver.files.single().second, "width $width")
            }
        }
    }

    @Test fun platformsThatCannotSaveAFileDrawNoSaveAction() {
        render(null, 390) { NewRecoveryCodeScreen(NewRecoveryCode(kit), compact = true, savedChanged = {}, done = {}) }.use { ui ->
            assertTrue(ui.has("Copy code"))
            assertFalse(ui.has("Save as file"), "absent, never disabled")
        }
        render(null, 390) { RecoveryCodesScreen(kit, busy = false, error = null, proceed = {}, signIn = {}) }.use { ui ->
            assertTrue(ui.has("Copy"))
            assertFalse(ui.has("Save as file"))
        }
    }

    @Test fun televisionNeverOffersSaveAsFile() {
        render(Saver(), 1920) { RecoveryCodesScreen(kit, busy = false, error = null, proceed = {}, signIn = {}, television = true) }.use { ui ->
            assertTrue(ui.has("Save your recovery code"))
            assertFalse(ui.has("Save as file"))
        }
    }

    private fun render(saver: TextFileSaver?, width: Int, content: @Composable () -> Unit): Ui {
        val scene = ImageComposeScene(width, 1000, Density(1f)) {
            CompositionLocalProvider(LocalTextFileSaver provides { saver }) {
                ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) { content() } }
            }
        }
        return Ui(scene).also { it.frames() }
    }

    private class Ui(val scene: ImageComposeScene) : AutoCloseable {
        private var frame = 0L
        fun frames(count: Int = 8) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun texts(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        fun has(value: String) = nodes().any { value in texts(it) }
        fun disabled(value: String) = nodes().any { value in texts(it) && it.config.contains(SemanticsProperties.Disabled) }
        fun click(value: String, expectClick: Boolean = true) {
            frame = scene.clickWhenReady(what = "a clickable '$value'", from = frame, click = { node ->
                val clicked = node.config[SemanticsActions.OnClick].action!!.invoke()
                if (expectClick) assertTrue(clicked)
            }) { nodes().lastOrNull { value in texts(it) && it.config.contains(SemanticsActions.OnClick) } }
            frames()
        }
        override fun close() = scene.close()
    }
}
