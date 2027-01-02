package org.viptv.app

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.awt.Dimension
import java.io.File
import kotlin.system.exitProcess
import kotlinx.coroutines.flow.first
import org.viptv.app.connection.offMainRemoteFactory
import org.viptv.app.features.player.DesktopPlayerKeyHost
import org.viptv.app.features.player.LocalDesktopPlayerKeyHost
import org.viptv.app.features.player.LocalPlayerKeep
import org.viptv.app.features.player.PlayerKeep
import org.viptv.app.player.DesktopMediaSessions
import org.viptv.app.player.mpv.LocalMpvStage
import org.viptv.app.player.mpv.MpvStage
import org.viptv.app.player.mpv.MpvStageContent
import org.viptv.app.player.mpv.mpvGlRequested
import org.viptv.app.player.playbackAwakeKeeper
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.Screen
import org.viptv.app.state.SourceMemory
import org.viptv.app.state.collectOwnState
import org.viptv.app.state.foregroundObserver
import org.viptv.app.state.navigate
import org.viptv.app.state.openSettingsSection
import org.viptv.app.state.reopenAfterUpdate
import org.viptv.app.state.reopenRoute
import org.viptv.app.state.restore
import org.viptv.app.updates.AppWithUpdates
import org.viptv.app.updates.DesktopExitHost
import org.viptv.app.updates.DesktopUpdateEffects
import org.viptv.app.updates.desktopUpdates
import org.viptv.app.updates.showUpdatingScreen
import org.viptv.app.updates.windowClose
import org.viptv.app.updates.updatePromptAllowed
import org.viptv.app.updates.updateFeeds

fun main() {
    if (System.getProperty("org.graalvm.nativeimage.imagecode") == "runtime" && System.getProperty("java.home").isNullOrEmpty()) {
        // Skiko loads libjawt.so relative to java.home, which Native Image leaves unset.
        val executable = ProcessHandle.current().info().command().orElseThrow()
        System.setProperty("java.home", File(executable).absoluteFile.parent)
    }
    // Suppress AWT's native resize background erase so expanding the window never flashes white.
    System.setProperty("sun.awt.noerasebackground", "true")
    System.getenv("VIPTV_DESKTOP_BUILD_RESULT")?.let { org.viptv.app.updates.verifyDesktopBuild(it); return }
    SourceMemory.useDeviceStorage()
    if (System.getenv("VIPTV_MPV_SMOKE_TEST") != null) { org.viptv.app.player.mpv.verifyPackagedMpv(); return }
    if (System.getenv("VIPTV_MAC_NOW_PLAYING_SMOKE_TEST") != null) { org.viptv.app.player.verifyPackagedMacNowPlaying(); return }
    if (System.getenv("VIPTV_TORRENT_SMOKE_TEST") != null) { verifyPackagedTorrentRuntime(); return }
    if (System.getenv("VIPTV_TORRENT_BENCH_INPUT") != null) { launchDesktopTorrentBenchmark(); return }
    if (System.getenv("VIPTV_ENGINE_SMOKE_TEST") == "1") { verifyPackagedLocalEngine(); return }
    if (System.getenv("VIPTV_DESKTOP_PLAYER_QA") == "1") { launchDesktopPlayerQa(); return }
    configureDesktopApplicationIdentity()
    if (System.getenv("VIPTV_UI_PREVIEW") == "1") launchUiPreview() else launchApplication()
}

private fun launchApplication() {
    if (desktopIsMac()) disableAppKitFullscreenMenuItem()
    var gracefulExit: DesktopGracefulExit? = null
    application(exitProcessOnExit = false) { DesktopApplication { gracefulExit = it } }
    gracefulExit?.answerQuits()
    exitProcess(0)
}

@Composable
private fun ApplicationScope.DesktopApplication(created: (DesktopGracefulExit) -> Unit) {
    val windowState = rememberWindowState(width = 1100.dp, height = 720.dp)
    val mac = remember { System.getProperty("os.name").startsWith("Mac") }
    val scope = rememberCoroutineScope()
    val stage = remember { if (mpvGlRequested()) null else MpvStage() }
    var mainWindow by remember { mutableStateOf<java.awt.Window?>(null) }
    var smallWindow by remember { mutableStateOf<java.awt.Window?>(null) }
    val pip = remember {
        DesktopPip(scope, ApplicationController(scope.childScope(), remoteFactory = offMainRemoteFactory)) { side ->
            stage?.awaitDrawn { if (side == PipSide.Main) mainWindow else smallWindow }
        }
    }
    val keep = remember { PlayerKeep() }
    val controller = pip.main
    val currentController = rememberUpdatedState(controller)
    var visible by remember { mutableStateOf(true) }
    val playerKeys = remember { DesktopPlayerKeyHost() }
    val pipKeys = remember { DesktopPlayerKeyHost() }
    val updates = remember {
        desktopUpdates(scope, File(desktopDataDirectory(), "viptv-experiment"), DesktopExitHost(pip::controllers, ::exitApplication),
            feeds = { pip.main.updateFeeds(it) })?.also { found ->
            found.updater.currentRoute = { pip.main.reopenRoute() }
            found.updater.takeReopenRoute()?.let(controller::reopenAfterUpdate)
        }
    }
    val gracefulExit = remember(pip, scope) {
        DesktopGracefulExit(pip::controllers, scope, 3_000,
            windowClose = { updates?.updater.windowClose() },
            awaitInstall = { updates?.updater?.state?.first { !showUpdatingScreen(it.status) } },
            hide = { visible = false; playbackAwakeKeeper().releaseAll(); DesktopMediaSessions.releaseAll() },
            exit = { exitApplication() }).also(created)
    }
    val requestClose = gracefulExit::requestClose
    val openSettings = { with(currentController.value) { if (state.value.screen != Screen.Settings) navigate(Screen.Settings) } }
    val openAbout = { currentController.value.openSettingsSection("About") }
    val desktopHandlers = remember(mac) { if (mac) macDesktopHandlers() else null }
    if (desktopHandlers != null) {
        DisposableEffect(desktopHandlers) {
            installMacDesktopHandlers(desktopHandlers, gracefulExit::requestQuit, openAbout, openSettings)
            onDispose { clearMacDesktopHandlers(desktopHandlers) }
        }
    }
    val updateState = updates?.updater?.state?.collectAsState()?.value
    val updateStatus = updateState?.status
    val updating by rememberUpdatedState(updateStatus != null && showUpdatingScreen(updateStatus))
    val fullscreenShortcut = remember { DesktopFullscreenShortcut() }
    stage?.let { MpvStageContent(it) }
    DesktopAppWindow(requestClose, "VIPTV", windowState, framed = !mac, visible = visible,
        onPreviewKeyEvent = { event -> fullscreenShortcut.handle(event, mac) || updating },
        onKeyEvent = playerKeys::dispatchFallback) {
        val globalBack = remember(controller) { GlobalBack(controller) }
        val base = remember { desktopDataDirectory() }
        DisposableEffect(window) { mainWindow = window; onDispose { mainWindow = null } }
        DesktopControllerLifecycle(pip, "$base/viptv-experiment/local.sqlite")
        LaunchedEffect(window) {
            windowState.isMinimized = false; window.toFront()
            window.minimumSize = Dimension(420, 360)
        }
        val density = LocalDensity.current
        val placement = remember { DesktopWindowPlacement(windowState) }
        fun currentBounds(): FloatingBounds = windowState.size to with(density) { DpOffset(window.x.toDp(), window.y.toDp()) }
        // Restore the floating bounds in a separate effect: setting the size in the same click is swallowed while maximised or fullscreen.
        LaunchedEffect(windowState.placement) {
            if (windowState.placement == WindowPlacement.Floating) {
                placement.takeFloatingBounds()?.let { (size, position) ->
                    windowState.size = size
                    windowState.position = WindowPosition(position.x, position.y)
                }
            }
        }
        val maximize = { placement.maximize(currentBounds()) }
        LaunchedEffect(windowState.placement) { placement.rememberResting() }
        val toggleFullscreen = { placement.toggleFullscreen(currentBounds()) }
        SideEffect {
            fullscreenShortcut.toggle = toggleFullscreen
            pip.leaveFullscreen = { if (placement.fullscreen) { toggleFullscreen(); awaitRestingWindow(mac) } }
            pip.bringMainForward = { windowState.isMinimized = false; bringWindowToFront(window) }
            pip.smallFocused = { smallWindow?.isFocused == true }
        }
        val minimize = { windowState.isMinimized = true }
        val controls = DesktopWindowControls(minimize = minimize, maximize = maximize,
            close = requestClose, maximized = placement.maximized, fullscreen = placement.fullscreen, toggleFullscreen = toggleFullscreen,
            doubleClickTitleBar = { doubleClickTitleBar(if (mac) macTitleBarDoubleClick() else TitleBarDoubleClick.Maximize, minimize, maximize) })
        updates?.let { DesktopUpdateEffects(it, controller, pip.playing != null, window) }
        val state by controller.state.collectOwnState()
        val playingKeys = if (pip.playing != null) pipKeys else playerKeys
        if (mac) {
            val menuActions = DesktopMenuActions(
                requestClose = requestClose,
                minimize = controls.minimize,
                zoom = controls.maximize,
                toggleFullscreen = controls.toggleFullscreen,
                focusSearch = { bringWindowToFront(window); playerKeys.focusSearch?.invoke() },
                openAbout = openAbout,
                openSettings = openSettings,
                playPause = { playingKeys.togglePlayPause?.invoke() },
                skipBackward = { playingKeys.skipBackward?.invoke() },
                skipForward = { playingKeys.skipForward?.invoke() },
                textCommand = { command -> dispatchDesktopTextCommand(window, command) },
            )
            DesktopWindowMenuBar(desktopApplicationMenus(state.screen, controls.fullscreen), menuActions::perform)
        }
        CompositionLocalProvider(LocalDesktopPlayerKeyHost provides playerKeys, LocalMpvStage provides stage, LocalPlayerKeep provides keep) {
            org.viptv.app.player.mpv.MpvWindow(window) {
                AppWithUpdates(updates?.updater, television = false, promptAllowed = state.let { pip.playing == null && controller.updatePromptAllowed(updateState?.asked == true) },
                    updatingChrome = {
                        DesktopWindowDraggableArea(Modifier.fillMaxWidth()) { DesktopWindowOnlyTitleBar(mac, controls) }
                    }) {
                    DesktopShell(controller, globalBack, mac, controls, manageControllerLifecycle = false, openPictureInPicture = if (stage != null) pip::open else null,
                        defaultServer = remember { desktopDefaultServer() },
                        titleBarArea = { bar -> DesktopWindowDraggableArea(Modifier.fillMaxWidth()) { bar() } })
                }
            }
        }
    }
    if (stage != null) pip.playing?.let { playing ->
        key(playing) {
            DesktopPipWindow(pip, playing, stage, keep, remember { PipMemory() }, pipKeys, mainWindow, visible,
                onPreviewKeyEvent = { updating }, opened = { smallWindow = it })
        }
    }
}

@Composable
private fun DesktopControllerLifecycle(pip: DesktopPip, localDatabase: String) {
    LaunchedEffect(pip) { pip.main.restore(localDatabase) }
    DisposableEffect(pip) { onDispose { pip.disconnect() } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(pip.main, lifecycle) {
        val observer = pip.main.foregroundObserver()
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

internal fun desktopDataDirectory(): String = when {
    System.getProperty("os.name").startsWith("Windows") -> System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home")
    System.getProperty("os.name").startsWith("Mac") -> System.getProperty("user.home") + "/Library/Application Support"
    else -> System.getenv("XDG_DATA_HOME") ?: System.getProperty("user.home") + "/.local/share"
}
