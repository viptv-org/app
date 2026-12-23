package org.viptv.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.coroutines.launch
import org.viptv.app.features.player.LocalPlayerSessions
import org.viptv.app.features.player.PlayerSession
import org.viptv.app.player.IosPlayback
import org.viptv.app.state.Screen
import org.viptv.app.state.SourceMemory
import org.viptv.app.theme.Palette
import platform.UIKit.UIColor

/** iOS entry: remote-first, browser-parity. The Swift shell (app/iosApp)
 *  presents this controller; local-engine parity via cinterop is a follow-up. */
fun MainViewController() = run {
    SourceMemory.useDeviceStorage()
    ComposeUIViewController {
        CompositionLocalProvider(LocalPlayerSessions provides { controller, scope ->
            scope.launch { controller.state.collect { PlayerWindow.fullScreen = it.screen == Screen.Player } }
            PlayerSession(controller, IosPlayback, scope)
        }) { App(browser = true) }
    }.apply {
        val background = Palette.background
        view.backgroundColor = UIColor(
            red = background.red.toDouble(),
            green = background.green.toDouble(),
            blue = background.blue.toDouble(),
            alpha = 1.0,
        )
    }
}
