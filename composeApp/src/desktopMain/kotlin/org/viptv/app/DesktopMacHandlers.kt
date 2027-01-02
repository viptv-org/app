package org.viptv.app

import java.awt.Desktop
import java.awt.desktop.AboutHandler
import java.awt.desktop.PreferencesHandler
import java.awt.desktop.QuitHandler
import java.awt.desktop.QuitResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.closeForExit
import org.viptv.app.updates.WindowClose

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
    requestQuit: (QuitResponse) -> Unit,
    openAbout: () -> Unit,
    openSettings: () -> Unit,
) {
    handlers.setQuitHandler { _, response -> requestQuit(response) }
    handlers.setAboutHandler { openAbout() }
    handlers.setPreferencesHandler { openSettings() }
}

internal fun clearMacDesktopHandlers(handlers: MacDesktopHandlers) {
    handlers.setQuitHandler(null)
    handlers.setAboutHandler(null)
    handlers.setPreferencesHandler(null)
}

internal class DesktopGracefulExit(
    private val controllers: () -> List<ApplicationController>,
    private val scope: CoroutineScope,
    private val timeoutMillis: Long,
    private val installTimeoutMillis: Long = 5_000,
    private val windowClose: () -> WindowClose = { WindowClose.Exit },
    private val awaitInstall: suspend () -> Unit = {},
    private val hide: () -> Unit,
    private val exit: () -> Unit,
) {
    private enum class Phase { Open, Installing, Closing }

    private val exitScope = CoroutineScope(scope.coroutineContext + SupervisorJob())
    private var phase = Phase.Open
    private val heldQuits = mutableListOf<QuitResponse>()

    fun requestClose() {
        if (phase != Phase.Open) return
        when (windowClose()) {
            WindowClose.Exit -> close()
            WindowClose.Stay -> Unit
            WindowClose.ExitAfterInstall -> {
                phase = Phase.Installing
                hide()
                exitScope.launch { awaitInstall(); close() }
            }
        }
    }

    fun requestQuit(response: QuitResponse) {
        requestClose()
        if (phase == Phase.Open) { response.cancelQuit(); return }
        heldQuits += response
        if (phase == Phase.Installing) exitScope.launch { delay(installTimeoutMillis); close() }
    }

    // On macOS performQuit ends the process, so this runs last.
    fun answerQuits() {
        val held = heldQuits.toList()
        heldQuits.clear()
        held.forEach(QuitResponse::performQuit)
    }

    private fun close() {
        if (phase == Phase.Closing) return
        phase = Phase.Closing
        hide()
        exitScope.launch {
            try { controllers().closeForExit(timeoutMillis, exit) } finally { exitScope.cancel() }
        }
    }
}
