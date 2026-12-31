@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import kotlinx.browser.window

internal class BrowserHlsErrors(input: PlaybackInput, private val failed: () -> Unit) {
    private val retry = input.retryWithVideoConversion
    private val playlist = retry?.let { gatewayPlaylist(input.uri) }
    private var removeListener: (() -> Unit)? = null
    private var probe: JsAny? = null
    private var waitingForHls: Int? = null
    private var finished = false

    fun attach(hls: Hls) {
        val event = Hls.Events.ERROR
        val listener = listenForHlsError(hls, event, playlist) { finish(it) }
        removeListener = { removeHlsErrorListener(hls, event, listener) }
    }

    fun mediaFailed(code: Int?) {
        if (finished || probe != null || waitingForHls != null) return
        when {
            playlist == null -> finish(false)
            // The play promise can reject before hls.js publishes the playlist response.
            removeListener != null -> waitingForHls = window.setTimeout({ finish(false); null }, 500)
            code == 2 || code == 4 -> probe = checkNativePlaylist(playlist) { finish(it) }
            else -> finish(false)
        }
    }

    private fun finish(compatibleDeliveryRequired: Boolean) {
        if (finished) return
        close()
        if (compatibleDeliveryRequired && retry != null) retry() else failed()
    }

    fun close() {
        finished = true
        waitingForHls?.let { window.clearTimeout(it) }
        waitingForHls = null
        removeListener?.invoke()
        removeListener = null
        probe?.let { abortPlaylistCheck(it) }
        probe = null
    }
}

@JsFun("""uri => {
 try {
   const url = new URL(uri);
   if (url.protocol !== 'https:' || url.username || url.password ||
       !/\/media\/[\w-]+\/[\w-]+\/(master|index)\.m3u8$/.test(url.pathname)) return null;
   url.hash = '';
   return url.href;
 } catch (_) { return null; }
}""")
private external fun gatewayPlaylist(uri: String): String?

// Keep the exact JavaScript listener for off(): a Kotlin callback converted twice need not keep its JS identity.
@JsFun("""(hls, event, playlist, failed) => {
 const master = playlist && new URL(playlist).pathname.endsWith('/master.m3u8');
 const child = name => new URL(name, playlist).href;
 const index = master ? child('index.m3u8') : playlist;
 const audio = master ? child('audio.m3u8') : null;
 const listener = (_, data) => {
   const xhr = data?.networkDetails;
   const expected = data?.details === 'manifestLoadError' ? playlist :
     data?.details === 'levelLoadError' ? index : data?.details === 'audioTrackLoadError' ? audio : null;
   let refused = false;
   if (expected && data.type === 'networkError' && data.url === expected && xhr?.responseURL === expected &&
       data.response?.code === 406 && xhr.status === 406) {
     try { refused = JSON.parse(xhr.responseText)?.error?.code === 'compatible_delivery_required'; } catch (_) {}
   }
   if (refused || data?.fatal === true) failed(refused);
 };
 hls.on(event, listener);
 return listener;
}""")
private external fun listenForHlsError(hls: Hls, event: String, playlist: String?, failed: (Boolean) -> Unit): JsAny

@JsFun("""(hls, event, listener) => { hls.off(event, listener); }""")
private external fun removeHlsErrorListener(hls: Hls, event: String, listener: JsAny)

// Native HLS hides HTTP errors. HEAD would also discard the gateway's reason.
@JsFun("""(playlist, finish) => {
 const index = new URL(playlist).pathname.endsWith('/master.m3u8') ? new URL('index.m3u8', playlist).href : playlist;
 const controller = new AbortController();
 const timer = setTimeout(() => controller.abort(), 1500);
 fetch(index, {signal: controller.signal, credentials: 'omit', referrerPolicy: 'no-referrer', redirect: 'error', cache: 'no-store'})
   .then(response => {
     if (response.status !== 406 || response.url !== index) return false;
     return response.json().then(body => body?.error?.code === 'compatible_delivery_required');
   })
   .catch(() => false)
   .then(refused => { clearTimeout(timer); controller.abort(); finish(refused); });
 return controller;
}""")
private external fun checkNativePlaylist(playlist: String, finish: (Boolean) -> Unit): JsAny

@JsFun("""controller => { controller.abort(); }""")
private external fun abortPlaylistCheck(controller: JsAny)
