package org.viptv.app

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.viptv.app.features.player.DesktopPlayerKeyHost
import org.viptv.app.features.player.LocalDesktopPlayerKeyHost
import org.viptv.app.state.*
import org.viptv.app.theme.ViptvTheme

internal class DesktopWindowControls(
    val minimize: () -> Unit,
    val maximize: () -> Unit,
    val close: () -> Unit,
    val maximized: Boolean = false,
    val fullscreen: Boolean = false,
    val toggleFullscreen: () -> Unit = {},
)

internal fun titleBarDoubleClick(screen: Screen, controls: DesktopWindowControls): () -> Unit =
    if (screen == Screen.Player) controls.toggleFullscreen else controls.maximize

@Composable
internal fun DesktopShell(
    controller: ApplicationController,
    globalBack: GlobalBack,
    mac: Boolean,
    controls: DesktopWindowControls,
    localDatabase: String? = null,
    manageControllerLifecycle: Boolean = true,
    defaultServer: String = "",
    titleBarArea: @Composable (@Composable () -> Unit) -> Unit = { it() },
) {
    val state by controller.state.collectAsState()
    var menuOpen by remember { mutableStateOf(false) }
    var offlineDismissed by remember { mutableStateOf(false) }
    // A reconnect (or a different failure) clears the flag, so the next outage shows the bar again.
    LaunchedEffect(state.error) { if (state.error != ServerUnreachableMessage) offlineDismissed = false }
    val playerKeys = LocalDesktopPlayerKeyHost.current ?: remember { DesktopPlayerKeyHost() }
    CompositionLocalProvider(LocalDesktopPlayerKeyHost provides playerKeys) {
    ViptvTheme(pointer = true) {
        DesktopBackInputs(globalBack, state) {
            Column(Modifier.fillMaxSize()) {
                if (state.screen != Screen.Player || !controls.fullscreen) {
                    titleBarArea {
                        DesktopTitleBar(state, mac, controller::navigate, controller::search,
                            { menuOpen = !menuOpen }, controls.minimize, controls.maximize, controls.close, Modifier,
                            back = if (globalBack.canGoBack(state)) globalBack::back else null,
                            forward = if (globalBack.canGoForward(state)) globalBack::forward else null,
                                                        maximized = controls.maximized,
                            onDoubleClick = titleBarDoubleClick(state.screen, controls),
                            submit = controller::submitSearch)
                    }
                }
                Box(Modifier.weight(1f)) {
                    App(localDatabase = localDatabase, desktopChrome = true, desktopMenuOpen = menuOpen, providedController = controller,
                        manageControllerLifecycle = manageControllerLifecycle, entryBackChanged = globalBack.routeBackChanged,
                        defaultServer = defaultServer,
                        desktopFullscreen = controls.fullscreen, toggleDesktopFullscreen = controls.toggleFullscreen)
                    if (state.screen == Screen.Home && state.error == ServerUnreachableMessage && !offlineDismissed) DesktopOfflineBar(
                        retry = controller::refresh,
                        dismiss = { offlineDismissed = true },
                        modifier = Modifier.align(Alignment.TopStart).padding(start = 72.dp))
                }
            }
        }
    }
    }
}
