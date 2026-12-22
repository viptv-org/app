package org.viptv.app.updates

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.Screen
import org.viptv.app.state.closeForExit

internal class DesktopExitHost(private val controller: ApplicationController, private val exitApplication: () -> Unit) : DesktopUpdateHost {
    override suspend fun prepareToExit() = controller.closeForExit(3_000) {}
    override fun exit() = exitApplication()
}

internal enum class WindowClose { Exit, Stay, ExitAfterInstall }

internal fun AppUpdater?.windowClose(): WindowClose = when {
    this == null -> WindowClose.Exit
    cancelInstall() -> WindowClose.Stay
    handingOff && relaunchesAfterUpdate -> WindowClose.ExitAfterInstall
    else -> WindowClose.Exit
}

@Composable
internal fun DesktopUpdateEffects(updates: DesktopUpdates, controller: ApplicationController, window: Window) {
    val updater = updates.updater
    val state by controller.state.collectAsState()
    val playing = state.screen == Screen.Player
    LaunchedEffect(updates) { updates.platform.started(updater) }
    LaunchedEffect(updater) { updater.checkHourlyWhileOpen() }
    LaunchedEffect(playing) { updater.playingChanged(playing) }
    LaunchedEffect(state.starting, state.localMode, controller.updateServerOrigin()) { if (!state.starting) updater.connectionChanged() }
    DisposableEffect(window, updater) {
        val focus = object : WindowAdapter() {
            override fun windowGainedFocus(event: WindowEvent) {
                val current = controller.state.value
                if (!current.starting) updater.foreground(playing = current.screen == Screen.Player)
            }
        }
        window.addWindowFocusListener(focus)
        onDispose { window.removeWindowFocusListener(focus) }
    }
}
