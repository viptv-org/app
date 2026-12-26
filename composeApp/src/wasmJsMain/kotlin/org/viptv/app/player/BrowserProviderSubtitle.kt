@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import kotlinx.browser.document
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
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
        video.appendChild(element)
        element.track.mode = TextTrackMode.HIDDEN
        val loaded = withTimeoutOrNull(4_000) {
            while (element.readyState.toInt() < 2) delay(20)
            element.readyState.toInt() == 2
        }
        check(loaded == true)
        val canonical = vtt.takeIf { input.gatewaySubtitleLease != null && bytes.size <= GATEWAY_CAPTION_BYTES }
        return BrowserProviderSubtitle(element, canonical, canonical?.let { runCatching { browserCaptionProof(element) }.getOrNull() })
    } catch (failure: Throwable) {
        element.remove()
        throw failure
    } finally {
        revokeSubtitleBlob(uri)
    }
}
