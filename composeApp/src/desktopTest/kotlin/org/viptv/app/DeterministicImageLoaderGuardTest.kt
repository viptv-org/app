package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import coil3.PlatformContext
import coil3.SingletonImageLoader
import java.io.File
import org.junit.Rule
import org.viptv.app.preview.UiPreview
import org.viptv.app.state.Screen
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

class DeterministicImageLoaderGuardTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val root = File("src/desktopTest/kotlin")

    private fun sources() = root.walkTopDown().filter { it.extension == "kt" }

    private fun sceneTests() = sources().filter { file -> file.name != SceneHelperFile && buildsScene(file.readText()) }

    private fun servesImagesOverARealSocket(file: File) = "HttpServer" in file.readText()

    private fun takesTheRuleFromItsCaller(file: File) = "images: " + "DeterministicImageLoaderRule" in file.readText()

    @Test fun everyDesktopSceneTestInstallsTheDeterministicImageLoader() {
        assertTrue(root.isDirectory, "run from composeApp: ${File(".").absolutePath}")
        val rule = "@get:Rule val deterministicImages = " + "DeterministicImageLoaderRule()"
        val missing = sceneTests()
            .filter { file -> rule !in file.readText() && !servesImagesOverARealSocket(file) && !takesTheRuleFromItsCaller(file) }
            .map { it.path }.sorted().toList()
        assertEquals(emptyList(), missing, "Scene tests render artwork through Coil; install $rule (app#844)")
    }

    @Test fun noDesktopSceneTestPacesFramesWithRealTimeSleeps() {
        assertTrue(root.isDirectory, "run from composeApp: ${File(".").absolutePath}")
        val pacing = Regex("""\.close\(\)\s*;\s*Thread\.sleep\(""")
        val offenders = sceneTests()
            .filter { pacing.containsMatchIn(it.readText()) && !servesImagesOverARealSocket(it) }
            .map { it.path }.sorted().toList()
        assertEquals(emptyList(), offenders, "The deterministic loader settles artwork within the frame; a sleep only races it (app#844)")
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun previewScenesKeepTheDeterministicImageLoader() {
        val context = PlatformContext.INSTANCE
        val installed = SingletonImageLoader.get(context)
        for (television in listOf(true, false)) {
            val scene = ImageComposeScene(1280, 800, Density(1f)) { ViptvTheme(television) { UiPreview(television = television, screen = Screen.Home) } }
            try { repeat(3) { scene.render(it * FRAME_NANOS).close() } } finally { scene.close() }
            assertSame(installed, SingletonImageLoader.get(context), "UiPreview replaced the test's image loader (television=$television)")
        }
    }
}
