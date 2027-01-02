package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import org.viptv.app.components.BehindCovers
import org.viptv.app.components.LocalScreenCovers
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.rememberScreenCovers
import org.viptv.app.features.player.DesktopPlayerKeyHost
import org.viptv.app.features.player.LocalDesktopPlayerKeyHost
import org.viptv.app.features.remote.RemoteScrim
import org.viptv.app.features.remote.TvRemoteOverlay
import org.viptv.app.features.remote.VizioRemoteEngine
import org.viptv.app.features.settings.LocalWatchOnTv
import org.viptv.app.features.settings.rememberWatchOnTvAvailable
import org.viptv.app.features.settings.rememberWatchOnTvState
import org.viptv.app.state.*
import org.viptv.app.theme.ViptvTheme

internal class DesktopWindowControls(
    val minimize: () -> Unit,
    val maximize: () -> Unit,
    val close: () -> Unit,
    val maximized: Boolean = false,
    val fullscreen: Boolean = false,
    val toggleFullscreen: () -> Unit = {},
    val doubleClickTitleBar: () -> Unit = maximize,
)

internal fun doubleClickTitleBar(setting: TitleBarDoubleClick, minimize: () -> Unit, maximize: () -> Unit) = when (setting) {
    TitleBarDoubleClick.Maximize -> maximize()
    TitleBarDoubleClick.Minimize -> minimize()
    TitleBarDoubleClick.None -> Unit
}

internal fun titleBarDoubleClick(screen: Screen, controls: DesktopWindowControls): () -> Unit =
    if (screen == Screen.Player) controls.toggleFullscreen else controls.doubleClickTitleBar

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
    remoteEngineFactory: ((String) -> VizioRemoteEngine?)? = null,
    openPictureInPicture: (() -> Unit)? = null,
) {
    val state by controller.state.collectOwnState()
    var menuOpen by remember { mutableStateOf(false) }
    var offlineDismissed by remember { mutableStateOf(false) }
    var remoteOpen by remember { mutableStateOf(false) }
    val remoteScope = rememberCoroutineScope()
    val watchOnTvState = LocalWatchOnTv.current ?: rememberWatchOnTvState()
    val watchOnTvPlatform = rememberWatchOnTvAvailable()
    val remoteTv = watchOnTvState.pairedTv().takeIf { watchOnTvPlatform }
    val simpleScreen = state.screen in listOf(Screen.Connect, Screen.Profiles, Screen.ProfilePin, Screen.ProfileEdit)
    LaunchedEffect(simpleScreen, remoteTv) { if (simpleScreen || remoteTv == null) remoteOpen = false }
    // A reconnect (or a different failure) clears the flag, so the next outage shows the bar again.
    LaunchedEffect(state.error) { if (state.error != ServerUnreachableMessage) offlineDismissed = false }
    val playerKeys = LocalDesktopPlayerKeyHost.current ?: remember { DesktopPlayerKeyHost() }
    val covers = rememberScreenCovers()
    CompositionLocalProvider(LocalDesktopPlayerKeyHost provides playerKeys, LocalWatchOnTv provides watchOnTvState, LocalScreenCovers provides covers) {
    ViptvTheme(pointer = true) {
        DesktopBackInputs(globalBack, state) {
            Column(Modifier.fillMaxSize()) {
                if (state.screen != Screen.Player || !controls.fullscreen) {
                    titleBarArea {
                        DesktopTitleBar(state, mac, controller::navigate, controller::search,
                            { menuOpen = !menuOpen }, controls.minimize, controls.maximize, controls.close,
                            Modifier.onFocusChanged { covers.focusBesides = it.hasFocus },
                            back = if (globalBack.canGoBack(state)) globalBack::back else null,
                            forward = if (globalBack.canGoForward(state)) globalBack::forward else null,
                            remote = if (remoteTv != null) ({ remoteOpen = !remoteOpen }) else null,
                            maximized = controls.maximized,
                            onDoubleClick = titleBarDoubleClick(state.screen, controls),
                            submit = controller::submitSearch)
                    }
                }
                Box(Modifier.weight(1f)) {
                    BehindCovers(covers) {
                        App(localDatabase = localDatabase, desktopChrome = true, desktopMenuOpen = menuOpen, providedController = controller,
                            manageControllerLifecycle = manageControllerLifecycle, entryBackChanged = globalBack.routeBackChanged,
                            defaultServer = defaultServer,
                            desktopFullscreen = controls.fullscreen, toggleDesktopFullscreen = controls.toggleFullscreen, openDesktopPictureInPicture = openPictureInPicture)
                        if (state.screen == Screen.Home && state.error == ServerUnreachableMessage && !offlineDismissed) DesktopOfflineBar(
                            retry = controller::refresh,
                            dismiss = { offlineDismissed = true },
                            modifier = Modifier.align(Alignment.TopStart).padding(start = 72.dp))
                    }
                    if (remoteOpen && remoteTv != null) {
                        Box(
                            Modifier.fillMaxSize()
                                .background(RemoteScrim)
                                .pointerClickable(interactionSource = null, indication = null, onClickLabel = "Close remote") { remoteOpen = false },
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            Box(
                                Modifier
                                    .padding(16.dp)
                                    .widthIn(max = 420.dp)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(24.dp))
                            ) {
                                TvRemoteOverlay(
                                    tv = remoteTv,
                                    devices = watchOnTvState.devices,
                                    receiverUrl = controller.connection?.accountDashboardUrl?.trimEnd('/')?.let { "$it/tv/?platform=vizio" } ?: "",
                                    swipeMode = watchOnTvState.value.remoteSwipe,
                                    onSwipeModeChange = watchOnTvState::setRemoteSwipe,
                                    scope = remoteScope,
                                    onClose = { remoteOpen = false },
                                    onPairAgain = { chosen ->
                                        remoteOpen = false
                                        watchOnTvState.beginRepair(chosen)
                                        controller.navigate(Screen.Settings)
                                        controller.showSettingsPage(SettingsPage("Watch on TV"))
                                    },
                                    onSelectDevice = { chosen -> watchOnTvState.select(chosen.origin) },
                                    onForgetDevice = { chosen ->
                                        watchOnTvState.remove(chosen.origin)
                                        if (watchOnTvState.devices.isEmpty()) remoteOpen = false
                                    },
                                    onAddDevice = {
                                        remoteOpen = false
                                        watchOnTvState.beginAdd()
                                        controller.navigate(Screen.Settings)
                                        controller.showSettingsPage(SettingsPage("Watch on TV"))
                                    },
                                    onUpdateDevice = watchOnTvState::update,
                                    onMoveDevice = { from, to -> watchOnTvState.move(from.origin, to) },
                                    engineFactory = remoteEngineFactory?.let { factory -> { factory(remoteTv.origin) } },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }
}
