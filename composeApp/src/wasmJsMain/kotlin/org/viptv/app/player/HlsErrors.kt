@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

internal class BrowserHlsErrors(input: PlaybackInput, private val failed: () -> Unit) {
    private val retry = input.retryWithVideoConversion
    private val index = retry?.let { gatewayIndex(input.uri) }
    private var removeListener: (() -> Unit)? = null
    private var probe: JsAny? = null
    private var finished = false

    fun attach(hls: Hls) {
        val event = Hls.Events.ERROR
        val listener = listenForHlsError(hls, event, index) { finish(it) }
        removeListener = { removeHlsErrorListener(hls, event, listener) }
    }

    fun mediaFailed(code: Int?) {
        if (finished || probe != null) return
        if (index != null && removeListener == null && (code == 2 || code == 4))
            probe = checkNativePlaylist(index) { finish(it) }
        else finish(false)
    }

    private fun finish(compatibleDeliveryRequired: Boolean) {
        if (finished) return
        finished = true
        if (compatibleDeliveryRequired && retry != null) retry() else failed()
    }

    fun close() {
        finished = true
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
   url.pathname = url.pathname.replace(/master\.m3u8$/, 'index.m3u8');
   url.hash = '';
   return url.href;
 } catch (_) { return null; }
}""")
private external fun gatewayIndex(uri: String): String?

// Keep the exact JavaScript listener for off(): a Kotlin callback converted twice need not keep its JS identity.
@JsFun("""(hls, event, index, failed) => {
 const listener = (_, data) => {
   const xhr = data?.networkDetails;
   let refused = false;
   if (index && data?.type === 'networkError' && (data.details === 'manifestLoadError' || data.details === 'levelLoadError') &&
       data.url === index && xhr?.responseURL === index && data.response?.code === 406 && xhr.status === 406) {
     try { refused = JSON.parse(xhr.responseText)?.error?.code === 'compatible_delivery_required'; } catch (_) {}
   }
   if (refused || data?.fatal === true) failed(refused);
 };
 hls.on(event, listener);
 return listener;
}""")
private external fun listenForHlsError(hls: Hls, event: String, index: String?, failed: (Boolean) -> Unit): JsAny

@JsFun("""(hls, event, listener) => { hls.off(event, listener); }""")
private external fun removeHlsErrorListener(hls: Hls, event: String, listener: JsAny)

// Native HLS hides HTTP errors. HEAD would also discard the gateway's reason.
@JsFun("""(index, finish) => {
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
private external fun checkNativePlaylist(index: String, finish: (Boolean) -> Unit): JsAny

@JsFun("""controller => { controller.abort(); }""")
private external fun abortPlaylistCheck(controller: JsAny)
