package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import java.awt.EventQueue
import java.awt.Toolkit

@OptIn(ExperimentalComposeUiApi::class)
internal fun uiScene(width: Int, height: Int, density: Density = Density(1f), content: @Composable () -> Unit) =
    ImageComposeScene(width, height, density, coroutineContext = UiSceneDispatcher, content = content)

@OptIn(ExperimentalComposeUiApi::class)
internal fun ImageComposeScene.renderFrame(timeNanos: Long) {
    render(timeNanos).close()
    pumpSceneEvents()
}

// A scene coroutine posted to the event thread waits for this queue to run, so each frame runs what the scene posted during it on the thread that rendered it.
internal fun pumpSceneEvents() {
    check(EventQueue.isDispatchThread()) { "drive scenes from a test with UiThreadRule" }
    val loop = Toolkit.getDefaultToolkit().systemEventQueue.createSecondaryLoop()
    EventQueue.invokeLater { loop.exit() }
    loop.enter()
}

const val SceneHelperFile = "UiScene.kt"

private val sourceNoise = Regex("\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])+'|//[^\\n]*|/\\*[\\s\\S]*?\\*/")
private val sceneCreators = Regex("\\b(?:ImageComposeScene|uiScene)\\s*\\(")

internal fun maskedSource(source: String): String = sourceNoise.replace(source) { " ".repeat(it.value.length) }

internal fun buildsScene(source: String): Boolean = sceneCreators.containsMatchIn(maskedSource(source))
