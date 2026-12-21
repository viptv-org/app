package org.viptv.app

import java.awt.Desktop
import java.awt.desktop.AboutHandler
import java.awt.desktop.PreferencesHandler
import java.awt.desktop.QuitHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.closeForExit

internal interface MacDesktopHandlers {
    fun setQuitHandler(handler: QuitHandler?)
    fun setAboutHandler(handler: AboutHandler?)
    fun setPreferencesHandler(handler: PreferencesHandler?)
}

private class AwtMacDesktopHandlers(private val desktop: Desktop) : MacDesktopHandlers {
    override fun setQuitHandler(handler: QuitHandler?) = desktop.setQuitHandler(handler)
    override fun setAboutHandler(handler: AboutHandler?) = desktop.setAboutHandler(handler)
    override fun setPreferencesHandler(handler: PreferencesHandler?) = desktop.setPreferencesHandler(handler)
}

internal fun macDesktopHandlers(): MacDesktopHandlers? {
    if (!Desktop.isDesktopSupported()) return null
    val desktop = Desktop.getDesktop()
    val actions = listOf(Desktop.Action.APP_QUIT_HANDLER, Desktop.Action.APP_ABOUT, Desktop.Action.APP_PREFERENCES)
    return desktop.takeIf { supported -> actions.all(supported::isSupported) }?.let(::AwtMacDesktopHandlers)
}

internal fun installMacDesktopHandlers(
    handlers: MacDesktopHandlers,
    requestClose: () -> Unit,
    openAbout: () -> Unit,
    openSettings: () -> Unit,
) {
    handlers.setQuitHandler { _, response ->
        requestClose()
        response.cancelQuit()
    }
    handlers.setAboutHandler { openAbout() }
    handlers.setPreferencesHandler { openSettings() }
}

internal fun clearMacDesktopHandlers(handlers: MacDesktopHandlers) {
    handlers.setQuitHandler(null)
    handlers.setAboutHandler(null)
    handlers.setPreferencesHandler(null)
}

internal class DesktopGracefulExit(
    private val controller: ApplicationController,
    private val scope: CoroutineScope,
    private val timeoutMillis: Long,
    private val hide: () -> Unit,
    private val exit: () -> Unit,
) {
    private var closing = false

    fun requestClose() {
        if (closing) return
        closing = true
        hide()
        scope.launch { controller.closeForExit(timeoutMillis, exit) }
    }
}
