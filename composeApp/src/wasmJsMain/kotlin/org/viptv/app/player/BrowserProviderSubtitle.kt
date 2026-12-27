@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import kotlinx.browser.document
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import org.w3c.dom.*

internal data class BrowserProviderSubtitle(
    val element: HTMLTrackElement,
    val canonicalVtt: String?,
    val proof: BrowserCaptionProof?,
)

internal suspend fun loadBrowserSubtitle(input: PlaybackInput, video: HTMLVideoElement, id: Int, restore: Long?): BrowserProviderSubtitle {
    val candidate = requireNotNull(input.providerSubtitle(id))
    val bytes = withTimeoutOrNull(8_000) { input.loadProviderSubtitle(candidate.id, restore) } ?: error("Subtitle load timed out")
    val element = document.createElement("track") as HTMLTrackElement
    val vtt = bytes.decodeToString()
    val uri = subtitleBlob(vtt)
    try {
        element.kind = "subtitles"
        element.label = candidate.label
        element.srclang = candidate.language
        element.src = uri
        markBrowserProviderTrack(element)
        markBrowserProviderTrackId(element, candidate.id)
        video.appendChild(element)
        element.track.mode = TextTrackMode.HIDDEN
        val loaded = withTimeoutOrNull(4_000) {
            while (element.readyState.toInt() < 2) delay(20)
            element.readyState.toInt() == 2
        }
        check(loaded == true)
        if (input.authorizedTimingRelease.timingReleaseToken() != null && input.gatewayAudioIdentity != null &&
            bytes.size <= GATEWAY_CAPTION_BYTES) {
            // Hash only canonical caption text. Source URLs and playback credentials stay outside timing memory.
            val exactText = runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
            val digest = exactText?.let { withTimeoutOrNull(1_000) { browserCaptionDigest(it) } }
            if (digest != null) input.identifyProviderTiming(candidate.id, digest)
        }
        val canonical = vtt.takeIf { input.gatewaySubtitleLease != null && bytes.size <= GATEWAY_CAPTION_BYTES }
        return BrowserProviderSubtitle(element, canonical, canonical?.let { runCatching { browserCaptionProof(element) }.getOrNull() })
    } catch (failure: Throwable) {
        element.remove()
        throw failure
    } finally {
        revokeSubtitleBlob(uri)
    }
}


internal suspend fun browserCaptionDigest(text: String): String? =
    suspendCancellableCoroutine { continuation ->
        computeBrowserCaptionDigest(text) { hash ->
            if (continuation.isActive) continuation.resume(hash.timingReleaseToken())
        }
    }

@JsFun("""(text, complete) => {
    try {
        if (!globalThis.crypto?.subtle) { complete(null); return; }
        globalThis.crypto.subtle.digest('SHA-256', new TextEncoder().encode(text)).then(
            bytes => complete(Array.from(new Uint8Array(bytes), byte => byte.toString(16).padStart(2, '0')).join('')),
            () => complete(null)
        );
    } catch (_) { complete(null); }
}""")
private external fun computeBrowserCaptionDigest(text: String, complete: (String?) -> Unit)
