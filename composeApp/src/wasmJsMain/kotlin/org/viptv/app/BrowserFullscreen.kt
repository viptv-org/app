@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent

@JsFun("""() => {
 const root = document.documentElement;
 if (!root) return false;
 if (document.fullscreenEnabled === true && typeof root.requestFullscreen === 'function') return true;
 if (document.webkitFullscreenEnabled === true && typeof root.webkitRequestFullscreen === 'function') return true;
 return false;
}""")
private external fun domFullscreenSupported(): Boolean

@JsFun("""() => Boolean(document.fullscreenElement || document.webkitFullscreenElement)""")
private external fun isDomFullscreen(): Boolean

@JsFun("""() => {
 const root = document.documentElement;
 if (!root) return false;
 try {
  if (document.fullscreenEnabled === true && typeof root.requestFullscreen === 'function') {
   const result = root.requestFullscreen();
   if (result && typeof result.catch === 'function') result.catch(() => {});
   return true;
  }
  if (document.webkitFullscreenEnabled === true && typeof root.webkitRequestFullscreen === 'function') {
   const result = root.webkitRequestFullscreen();
   if (result && typeof result.catch === 'function') result.catch(() => {});
   return true;
  }
 } catch (_) {}
 return false;
}""")
private external fun enterDomFullscreen(): Boolean

@JsFun("""() => {
 try {
  if (document.fullscreenElement && typeof document.exitFullscreen === 'function') {
   const result = document.exitFullscreen();
   if (result && typeof result.catch === 'function') result.catch(() => {});
   return true;
  }
  if (document.webkitFullscreenElement && typeof document.webkitExitFullscreen === 'function') {
   const result = document.webkitExitFullscreen();
   if (result && typeof result.catch === 'function') result.catch(() => {});
   return true;
  }
 } catch (_) {}
 return false;
}""")
private external fun exitDomFullscreen(): Boolean

@JsFun("""() => {
 const video = document.querySelector('#viptv-video-layer video');
 if (video) {
  if (typeof video.webkitEnterFullscreen !== 'function') return false;
  return video.readyState > 0 ? video.webkitSupportsFullscreen !== false : true;
 }
 return typeof HTMLVideoElement !== 'undefined' &&
  typeof HTMLVideoElement.prototype !== 'undefined' &&
  typeof HTMLVideoElement.prototype.webkitEnterFullscreen === 'function';
}""")
private external fun videoFullscreenSupported(): Boolean

@JsFun("""() => {
 const video = document.querySelector('#viptv-video-layer video');
 return Boolean(video && video.webkitDisplayingFullscreen === true);
}""")
private external fun isVideoFullscreen(): Boolean

@JsFun("""() => {
 const video = document.querySelector('#viptv-video-layer video');
 if (!video || typeof video.webkitEnterFullscreen !== 'function') return false;
 try {
  video.webkitEnterFullscreen();
  return true;
 } catch (_) {
  return false;
 }
}""")
private external fun enterVideoFullscreen(): Boolean

@JsFun("""() => {
 const video = document.querySelector('#viptv-video-layer video');
 if (!video || video.webkitDisplayingFullscreen !== true || typeof video.webkitExitFullscreen !== 'function') return false;
 try {
  video.webkitExitFullscreen();
  return true;
 } catch (_) {
  return false;
 }
}""")
private external fun exitVideoFullscreen(): Boolean

@JsFun("""(node) => {
 if (!node || typeof node !== 'object') return false;
 const el = node.nodeType === 1 ? node : node.parentElement;
 if (!el) return false;
 const tag = (el.tagName || '').toUpperCase();
 if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return true;
 if (el.isContentEditable) return true;
 return typeof el.closest === 'function' && Boolean(el.closest('input, textarea, select, [contenteditable]'));
}""")
private external fun isEditableNode(node: JsAny?): Boolean

private object DomBrowserFullscreenBackend : BrowserFullscreenBackend {
    override val domSupported: Boolean get() = domFullscreenSupported()
    override val videoSupported: Boolean get() = videoFullscreenSupported()
    override fun isActive(): Boolean = isDomFullscreen() || isVideoFullscreen()
    override fun enterDom(): Boolean = enterDomFullscreen()
    override fun exitDom(): Boolean = exitDomFullscreen()
    override fun enterVideo(): Boolean = enterVideoFullscreen()
    override fun exitVideo(): Boolean = exitVideoFullscreen()
}

@Composable
internal fun rememberBrowserFullscreen(): BrowserFullscreenController {
    val controller = remember { BrowserFullscreenController(DomBrowserFullscreenBackend) }
    DisposableEffect(controller) {
        val sync: (Event) -> Unit = { controller.onFullscreenChange() }
        document.addEventListener("fullscreenchange", sync)
        document.addEventListener("webkitfullscreenchange", sync)
        // Video fullscreen events on iOS Safari do not bubble, so capture catches them on dynamically mounted videos.
        document.addEventListener("webkitbeginfullscreen", sync, true)
        document.addEventListener("webkitendfullscreen", sync, true)
        document.addEventListener("loadedmetadata", sync, true)
        controller.onFullscreenChange()
        onDispose {
            document.removeEventListener("fullscreenchange", sync)
            document.removeEventListener("webkitfullscreenchange", sync)
            document.removeEventListener("webkitbeginfullscreen", sync, true)
            document.removeEventListener("webkitendfullscreen", sync, true)
            document.removeEventListener("loadedmetadata", sync, true)
        }
    }
    return controller
}

@Composable
internal fun BrowserPlayerFullscreenEffects(
    inPlayer: Boolean,
    shortcutAllowed: Boolean,
    fullscreen: BrowserFullscreenController,
    host: BrowserPlayerFullscreenHost,
) {
    val latestShortcutAllowed by rememberUpdatedState(shortcutAllowed)
    LaunchedEffect(inPlayer, fullscreen) {
        if (!inPlayer) fullscreen.exit()
    }
    DisposableEffect(fullscreen, host) {
        val escapeCapture: (Event) -> Unit = { event ->
            if (event is KeyboardEvent && event.key == "Escape" && fullscreen.onEscapeKeyDown()) {
                event.preventDefault()
                event.stopPropagation()
            }
        }
        val shortcutBubble: (Event) -> Unit = { event ->
            if (latestShortcutAllowed &&
                event is KeyboardEvent &&
                !event.defaultPrevented &&
                !event.isComposing &&
                !event.repeat &&
                !event.ctrlKey &&
                !event.altKey &&
                !event.metaKey &&
                !event.shiftKey &&
                (event.key == "f" || event.key == "F") &&
                !isEditableNode(event.target) &&
                !isEditableNode(document.activeElement) &&
                host.dispatchWindowShortcut()
            ) {
                event.preventDefault()
            }
        }
        window.addEventListener("keydown", escapeCapture, true)
        window.addEventListener("keydown", shortcutBubble)
        onDispose {
            window.removeEventListener("keydown", escapeCapture, true)
            window.removeEventListener("keydown", shortcutBubble)
        }
    }
}
