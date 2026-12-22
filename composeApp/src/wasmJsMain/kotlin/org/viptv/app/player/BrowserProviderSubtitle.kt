@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import kotlinx.browser.document
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.viptv.app.components.DomListeners
import org.w3c.dom.*

internal suspend fun selectBrowserSubtitle(input: PlaybackInput, video: HTMLVideoElement, id: Int?,
    tracks: MutableMap<Int, HTMLTrackElement>, listeners: DomListeners, blobs: MutableList<String>, cueLine: () -> Int, suppressEmbedded: () -> Unit = {},
    failed: (String) -> Unit): String? {
    val candidate = input.providerSubtitle(id)
    if (id != null) requireNotNull(candidate)
    var chosen = id?.let(tracks::get)
    if (candidate != null && chosen == null) {
        val content = requireNotNull(input.subtitleContent)(candidate.id)
        currentCoroutineContext().ensureActive()
        val uri = subtitleBlob(content.decodeToString()).also { blobs.add(it) }
        chosen = (document.createElement("track") as HTMLTrackElement).apply {
            kind = "subtitles"; label = candidate.label; srclang = candidate.language; src = uri
            listeners.on(this, "load") { placeProviderCues(this, input.timelineOffsetMillis / 1000.0, cueLine()) }
            listeners.on(this, "error") { if (track.mode == TextTrackMode.SHOWING) failed("track-load-failed") }
            video.appendChild(this)
        }
        tracks[requireNotNull(id)] = chosen
    }
    suppressEmbedded()
    disableBrowserTextTracks(video)
    chosen?.track?.mode = TextTrackMode.SHOWING
    return candidate?.id
}

@JsFun("""video => { for (const track of video.textTracks) track.mode = 'disabled'; }""")
private external fun disableBrowserTextTracks(video: HTMLVideoElement)
