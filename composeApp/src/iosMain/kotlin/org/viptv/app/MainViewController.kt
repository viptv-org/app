package org.viptv.app

import androidx.compose.ui.window.ComposeUIViewController
import org.viptv.app.state.SourceMemory
import org.viptv.app.theme.Palette
import platform.UIKit.UIColor

/** iOS entry: remote-first, browser-parity. The Swift shell (app/iosApp)
 *  presents this controller; local-engine parity via cinterop is a follow-up. */
fun MainViewController() = captionFixtureViewController() ?: run {
    SourceMemory.useDeviceStorage()
    ComposeUIViewController { App(browser = true) }.apply {
        val background = Palette.background
        view.backgroundColor = UIColor(
            red = background.red.toDouble(),
            green = background.green.toDouble(),
            blue = background.blue.toDouble(),
            alpha = 1.0,
        )
    }
}
