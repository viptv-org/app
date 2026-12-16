package org.viptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.time.TimeSource

internal interface BrowserFullscreenBackend {
    val domSupported: Boolean
    val videoSupported: Boolean
    fun isActive(): Boolean
    fun enterDom(): Boolean
    fun exitDom(): Boolean
    fun enterVideo(): Boolean
    fun exitVideo(): Boolean
}

private val monotonicOrigin = TimeSource.Monotonic.markNow()

internal fun browserMonotonicMillis(): Long = monotonicOrigin.elapsedNow().inWholeMilliseconds

internal const val ExternalFullscreenExitEscapeGraceMillis = 150L
internal const val ComposeFullscreenShortcutDedupeMillis = 50L

internal class BrowserFullscreenController(
    private val backend: BrowserFullscreenBackend,
    private val nowMillis: () -> Long = ::browserMonotonicMillis,
) {
    var active by mutableStateOf(backend.isActive())
        private set
    var supported by mutableStateOf(backend.domSupported || backend.videoSupported)
        private set

    private var programmaticExit = false
    private var suppressNextEscapeKeyUp = false
    private var externalExitAtMillis: Long? = null

    val toggle: (() -> Unit)?
        get() = if (supported) ::toggleFullscreen else null

    fun toggleFullscreen() {
        val currentlyActive = backend.isActive()
        active = currentlyActive
        supported = backend.domSupported || backend.videoSupported
        if (currentlyActive) {
            exit()
        } else if (backend.domSupported) {
            backend.enterDom()
            active = backend.isActive()
        } else if (backend.videoSupported) {
            backend.enterVideo()
            active = backend.isActive()
        }
    }

    fun exit() {
        val currentlyActive = backend.isActive()
        if (!currentlyActive && !active) return
        programmaticExit = true
        val requested = backend.exitDom() || backend.exitVideo()
        val remaining = backend.isActive()
        active = remaining
        if (!requested || !remaining) programmaticExit = false
    }

    fun onFullscreenChange() {
        val wasActive = active
        val nowActive = backend.isActive()
        active = nowActive
        supported = backend.domSupported || backend.videoSupported
        if (wasActive && !nowActive) {
            if (programmaticExit) {
                programmaticExit = false
            } else {
                suppressNextEscapeKeyUp = true
                externalExitAtMillis = nowMillis()
            }
        } else if (nowActive) {
            programmaticExit = false
            suppressNextEscapeKeyUp = false
            externalExitAtMillis = null
        }
    }

    fun onEscapeKeyDown(): Boolean {
        if (active) {
            suppressNextEscapeKeyUp = true
            return false
        }
        val exitedAt = externalExitAtMillis
        if (exitedAt != null && nowMillis() - exitedAt <= ExternalFullscreenExitEscapeGraceMillis) {
            externalExitAtMillis = null
            suppressNextEscapeKeyUp = true
            return true
        }
        suppressNextEscapeKeyUp = false
        externalExitAtMillis = null
        return false
    }

    fun consumeExitEscapeKeyUp(): Boolean {
        if (suppressNextEscapeKeyUp) {
            suppressNextEscapeKeyUp = false
            externalExitAtMillis = null
            return true
        }
        return active
    }

    fun consumeRecentExternalExit(): Boolean {
        val exitedAt = externalExitAtMillis ?: return false
        externalExitAtMillis = null
        return nowMillis() - exitedAt <= ExternalFullscreenExitEscapeGraceMillis
    }
}

internal class BrowserPlayerFullscreenHost(
    private val nowMillis: () -> Long = ::browserMonotonicMillis,
) {
    var toggleFromShortcut: (() -> Boolean)? = null
    private var lastComposeHandledAt: Long? = null

    fun markComposeHandled() {
        lastComposeHandledAt = nowMillis()
    }

    fun dispatchWindowShortcut(): Boolean {
        val recent = lastComposeHandledAt
        if (recent != null && nowMillis() - recent < ComposeFullscreenShortcutDedupeMillis) return false
        return toggleFromShortcut?.invoke() == true
    }
}

internal val LocalBrowserPlayerFullscreenHost = staticCompositionLocalOf<BrowserPlayerFullscreenHost?> { null }
