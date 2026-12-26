@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import kotlinx.browser.document
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.w3c.dom.*

internal suspend fun loadBrowserSubtitle(input: PlaybackInput, video: HTMLVideoElement, id: Int): HTMLTrackElement {
    val candidate = requireNotNull(input.providerSubtitle(id))
    val bytes = withTimeoutOrNull(8_000) { requireNotNull(input.subtitleContent)(candidate.id) } ?: error("Subtitle load timed out")
    val element = document.createElement("track") as HTMLTrackElement
    val uri = subtitleBlob(bytes.decodeToString())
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
        return element
    } catch (failure: Throwable) {
        element.remove()
        throw failure
    } finally {
        revokeSubtitleBlob(uri)
    }
}
