package org.viptv.app

import androidx.compose.runtime.*
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.browser.document
import kotlinx.browser.window
import org.viptv.app.connection.offMainRemoteFactory
import org.viptv.app.player.rememberBrowserPictureInPicture
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.Screen
import org.viptv.app.state.TitleLink
import org.viptv.app.state.WebLocation
import org.viptv.app.state.WebRoutes
import org.viptv.app.state.openWebLocation
import org.viptv.app.state.webPath
import org.viptv.app.state.webTitle
import org.viptv.app.components.LocalOpenTitleInNewTab
import org.viptv.app.components.back
import org.viptv.engine.wire.Card
import org.w3c.dom.PopStateEvent
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import kotlin.random.Random

@Composable
internal fun BrowserApp() {
    val scope = rememberCoroutineScope()
    val controller = remember {
        ApplicationController(scope, remoteFactory = offMainRemoteFactory).also {
            it.openWebLocation(WebRoutes.parse(window.location.pathname, window.location.search))
        }
    }
    val back = remember(controller) { GlobalBack(controller) }
    val state by controller.state.collectAsState()
    SideEffect { document.title = state.webTitle(controller.pendingWebLocation) }
    val fullscreen = rememberBrowserFullscreen()
    val pictureInPicture = rememberBrowserPictureInPicture()
    val fullscreenHost = remember { BrowserPlayerFullscreenHost() }
    // Escape that the focused content and any open dialog or menu let pass.
    NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = back.canGoBack(state),
        onBackCompleted = { if (!fullscreen.consumeRecentExternalExit()) back.back() })
    BrowserHistory(controller, back)
    BodyEscape(fullscreen)
    val inPlayer = state.screen == Screen.Player
    BrowserPlayerFullscreenEffects(
        inPlayer = inPlayer,
        shortcutAllowed = inPlayer && state.householdPinTitle == null,
        fullscreen = fullscreen,
        host = fullscreenHost,
    )
    CompositionLocalProvider(LocalBrowserPlayerFullscreenHost provides fullscreenHost, LocalOpenTitleInNewTab provides ::openTitleInNewTab) {
        App(
            browser = true,
            providedController = controller,
            entryBackChanged = back.routeBackChanged,
            browserFullscreen = fullscreen.active,
            toggleBrowserFullscreen = fullscreen.toggle,
            browserPictureInPicture = pictureInPicture.active,
            toggleBrowserPictureInPicture = pictureInPicture.toggle,
        )
    }
}

@Composable
private fun BrowserHistory(controller: ApplicationController, back: GlobalBack) {
    val history = remember(controller, back) {
        BrowserBackHistory(WindowSessionHistory(), { back.canGoBack(controller.state.value) }, { back.canGoForward(controller.state.value) },
            back::back, back::forward) { controller.state.value.webPath(controller.pendingWebLocation) }
    }
    DisposableEffect(history) {
        val listener: (Event) -> Unit = { event -> history.moved(WindowSessionHistory.index((event as PopStateEvent).state)) }
        window.addEventListener("popstate", listener)
        history.start()
        onDispose { window.removeEventListener("popstate", listener) }
    }
    val state by controller.state.collectAsState()
    LaunchedEffect(history) {
        snapshotFlow { Triple(back.canGoBack(state), back.canGoForward(state), state.webPath(controller.pendingWebLocation)) }
            .collect { history.changed() }
    }
}

// Before a click or Tab moves DOM focus into Compose, keys reach the page: Escape there takes the same Back.
@Composable
private fun BodyEscape(fullscreen: BrowserFullscreenController) {
    val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
    DisposableEffect(dispatcher, fullscreen) {
        val listener: (Event) -> Unit = { event ->
            if (event is KeyboardEvent && event.key == "Escape") {
                if (fullscreen.consumeExitEscapeKeyUp()) {
                    event.preventDefault()
                } else if (!event.defaultPrevented && document.activeElement == document.body) {
                    event.preventDefault()
                    dispatcher.back()
                }
            }
        }
        window.addEventListener("keyup", listener)
        onDispose { window.removeEventListener("keyup", listener) }
    }
}

private class WindowSessionHistory : SessionHistory {
    override fun push(index: Int, url: String?) = window.history.pushState(entry(index), "", url)
    override fun replace(index: Int, url: String?) = window.history.replaceState(entry(index), "", url)
    override fun go(delta: Int) = window.history.go(delta)

    companion object {
        private val load = Random.nextLong().toString(36)
        private fun entry(index: Int): JsAny = "viptv:$load:$index".toJsString()
        fun index(state: JsAny?): Int? = stateText(state)?.takeIf { it.startsWith("viptv:$load:") }?.substringAfterLast(':')?.toIntOrNull()
    }
}

private fun openTitleInNewTab(card: Card) {
    window.open(WebRoutes.path(WebLocation(Screen.Details, title = TitleLink.of(card))), "_blank", "noopener")
}

private fun stateText(state: JsAny?): String? = js("(typeof state === 'string') ? state : null")
