@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import kotlinx.browser.document
import org.w3c.dom.HTMLVideoElement
import org.w3c.dom.events.Event

@JsFun("""() => document.pictureInPictureEnabled === true &&
 typeof HTMLVideoElement !== 'undefined' && typeof HTMLVideoElement.prototype.requestPictureInPicture === 'function'""")
private external fun standardPictureInPictureEnabled(): Boolean

@JsFun("""() => {
 if (typeof document === 'undefined' || typeof HTMLVideoElement === 'undefined') return false;
 const standard = document.pictureInPictureEnabled === true &&
  typeof HTMLVideoElement.prototype.requestPictureInPicture === 'function';
 if (standard) return true;
 return typeof HTMLVideoElement.prototype.webkitSupportsPresentationMode === 'function' &&
  typeof HTMLVideoElement.prototype.webkitSetPresentationMode === 'function';
}""")
private external fun webkitPictureInPictureSupported(): Boolean

@JsFun("""() => Boolean(document.pictureInPictureElement)""")
private external fun documentInPictureInPicture(): Boolean

@JsFun("""(video) => {
 if (!video) return false;
 if (document.pictureInPictureElement === video) return true;
 return video.webkitPresentationMode === 'picture-in-picture';
}""")
private external fun videoInPictureInPicture(video: HTMLVideoElement): Boolean

@JsFun("""(video) => {
 if (!video) return false;
 try {
  if (document.pictureInPictureEnabled === true && typeof video.requestPictureInPicture === 'function') {
   const result = video.requestPictureInPicture();
   if (result && typeof result.catch === 'function') result.catch(() => {});
   return true;
  }
  if (typeof video.webkitSupportsPresentationMode === 'function' &&
      video.webkitSupportsPresentationMode('picture-in-picture') === true &&
      typeof video.webkitSetPresentationMode === 'function') {
   video.webkitSetPresentationMode('picture-in-picture');
   return true;
  }
 } catch (_) {}
 return false;
}""")
private external fun requestVideoPictureInPicture(video: HTMLVideoElement): Boolean

@JsFun("""(video) => {
 try {
  if (document.pictureInPictureElement && typeof document.exitPictureInPicture === 'function') {
   const result = document.exitPictureInPicture();
   if (result && typeof result.catch === 'function') result.catch(() => {});
   return true;
  }
  if (video && video.webkitPresentationMode === 'picture-in-picture' && typeof video.webkitSetPresentationMode === 'function') {
   video.webkitSetPresentationMode('inline');
   return true;
  }
 } catch (_) {}
 return false;
}""")
private external fun exitVideoPictureInPicture(video: HTMLVideoElement): Boolean

@JsFun("""(video, type, callback) => { const listener = () => callback(); video.addEventListener(type, listener); return listener; }""")
private external fun listenForPictureInPictureEvent(video: HTMLVideoElement, type: String, callback: () -> Unit): JsAny

@JsFun("""(video, type, listener) => { video.removeEventListener(type, listener); }""")
private external fun removePictureInPictureListener(video: HTMLVideoElement, type: String, listener: JsAny)

@JsFun("""(callback) => { setTimeout(callback, 0); }""")
private external fun deferPictureInPictureCheck(callback: () -> Unit)

internal object BrowserPictureInPictureVideo {
    private var current: HTMLVideoElement? = null
    private var orphan: HTMLVideoElement? = null
    private var releaseOrphan: (() -> Unit)? = null

    fun supported(): Boolean = browserPictureInPictureSupported(standardPictureInPictureEnabled(), webkitPictureInPictureSupported())

    fun active(): Boolean = documentInPictureInPicture() ||
        current?.let { videoInPictureInPicture(it) } == true || orphan?.let { videoInPictureInPicture(it) } == true

    fun attach(video: HTMLVideoElement) {
        current = video
        if (orphan != null && orphan !== video) closeOrphan()
    }

    fun enter(): Boolean = current?.let { requestVideoPictureInPicture(it) } == true

    fun exit(): Boolean {
        val video = when {
            current != null && videoInPictureInPicture(current!!) -> current
            orphan != null && videoInPictureInPicture(orphan!!) -> orphan
            documentInPictureInPicture() -> current ?: orphan
            else -> null
        } ?: return false
        return exitVideoPictureInPicture(video)
    }

    fun detach(video: HTMLVideoElement, cleanup: () -> Unit) {
        if (current === video) current = null
        if (!videoInPictureInPicture(video)) { cleanup(); return }
        if (current != null && current !== video) { exitVideoPictureInPicture(video); cleanup(); return }
        if (orphan != null && orphan !== video) closeOrphan()
        var released = false
        var leave: JsAny? = null
        var mode: JsAny? = null
        val release = {
            if (!released) {
                released = true
                leave?.let { removePictureInPictureListener(video, "leavepictureinpicture", it) }
                mode?.let { removePictureInPictureListener(video, "webkitpresentationmodechanged", it) }
                if (orphan === video) { orphan = null; releaseOrphan = null }
                cleanup()
            }
        }
        orphan = video
        releaseOrphan = release
        leave = listenForPictureInPictureEvent(video, "leavepictureinpicture") { release() }
        mode = listenForPictureInPictureEvent(video, "webkitpresentationmodechanged") { if (!videoInPictureInPicture(video)) release() }
        deferPictureInPictureCheck {
            if (current != null && current !== video) { exitVideoPictureInPicture(video); release() }
        }
    }

    private fun closeOrphan() {
        val video = orphan ?: return
        val release = releaseOrphan
        orphan = null
        releaseOrphan = null
        exitVideoPictureInPicture(video)
        release?.invoke()
    }
}

private object DomBrowserPictureInPictureBackend : BrowserPictureInPictureBackend {
    override val supported: Boolean get() = BrowserPictureInPictureVideo.supported()
    override fun isActive(): Boolean = BrowserPictureInPictureVideo.active()
    override fun enter(): Boolean = BrowserPictureInPictureVideo.enter()
    override fun exit(): Boolean = BrowserPictureInPictureVideo.exit()
}

@Composable
internal fun rememberBrowserPictureInPicture(): BrowserPictureInPictureController {
    val controller = remember { BrowserPictureInPictureController(DomBrowserPictureInPictureBackend) }
    DisposableEffect(controller) {
        val sync: (Event) -> Unit = { controller.onPictureInPictureChange() }
        document.addEventListener("enterpictureinpicture", sync, true)
        document.addEventListener("leavepictureinpicture", sync, true)
        document.addEventListener("webkitpresentationmodechanged", sync, true)
        controller.onPictureInPictureChange()
        onDispose {
            document.removeEventListener("enterpictureinpicture", sync, true)
            document.removeEventListener("leavepictureinpicture", sync, true)
            document.removeEventListener("webkitpresentationmodechanged", sync, true)
        }
    }
    return controller
}
