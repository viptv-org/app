package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import java.awt.Window
import kotlinx.coroutines.CoroutineScope
import org.viptv.app.features.player.DesktopPlayerKeyHost
import org.viptv.app.features.player.LocalPlayerKeep
import org.viptv.app.features.player.PlayerKeep
import org.viptv.app.player.mpv.*
import org.viptv.app.state.ApplicationController

@Stable
internal class DesktopPictureInPicture(scope: CoroutineScope, first: ApplicationController) {
    // GL textures belong to the window that made them, so that path has no picture in picture.
    val stage = if (mpvGlRequested()) null else MpvStage()
    private var mainWindow by mutableStateOf<Window?>(null)
    var smallWindow by mutableStateOf<Window?>(null); private set
    val pip = DesktopPip(scope, first) { side -> stage?.awaitDrawn { if (side == PipSide.Main) mainWindow else smallWindow } }
    val open: (() -> Unit)? = if (stage == null) null else pip::open
    private val keep = PlayerKeep()
    private val memory = PipMemory()
    private val smallKeys = DesktopPlayerKeyHost()
    val mainKeys = DesktopPlayerKeyHost()
    val playingKeys get() = if (pip.playing != null) smallKeys else mainKeys

    init {
        pip.smallFocused = { smallWindow?.isFocused == true }
        stage?.wantsPause = { input -> pip.controllers.map { it.state.value }.firstOrNull { it.playback === input }?.paused }
    }

    @Composable
    fun InMainWindow(window: Window, content: @Composable () -> Unit) {
        DisposableEffect(window) { mainWindow = window; onDispose { mainWindow = null } }
        CompositionLocalProvider(LocalMpvStage provides stage, LocalPlayerKeep provides keep) {
            MpvWindow(window) { Box(Modifier.fillMaxSize().ignoresPressFromOtherWindow()) { content() } }
        }
    }

    @Composable
    fun SmallWindow(visible: Boolean = true, onPreviewKeyEvent: (KeyEvent) -> Boolean = { false }) {
        val stage = stage ?: return
        MpvStageContent(stage)
        val playing = pip.playing ?: return
        key(playing) { DesktopPipWindow(pip, playing, stage, keep, memory, smallKeys, mainWindow, visible, onPreviewKeyEvent) { smallWindow = it } }
    }
}
