package org.viptv.app.player

import org.viptv.app.connection.subtitleMode
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import kotlinx.browser.document
import org.w3c.dom.HTMLVideoElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLTrackElement
import org.w3c.dom.*
import kotlinx.coroutines.CancellationException

private var nextCaptionStyle = 0
private class BrowserVideoLifetime { var active = false; var playRequest = 0L }

@OptIn(ExperimentalComposeUiApi::class, kotlin.js.ExperimentalWasmJsInterop::class)
@Composable
actual fun PlayerSurface(input: PlaybackInput, paused: Boolean, fill: Boolean, modifier: Modifier, observe: (PlayerFact) -> Unit, commands: kotlinx.coroutines.flow.Flow<PlayerCommand>) {
    val video = remember(input.id) { (document.createElement("video") as HTMLVideoElement).apply {
        controls = false
        preload = "auto"
        volume = input.initialVolume.coerceIn(0f, 1f).toDouble()
        style.width = "100%"; style.height = "100%"; style.objectFit = if (fill) "cover" else "contain"
        setAttribute("playsinline", "")
    } }
    val lifetime = remember(video) { BrowserVideoLifetime() }
    var hlsController by remember(video) { mutableStateOf<Hls?>(null) }
    val captionId = remember(video) { "viptv-caption-${++nextCaptionStyle}" }
    val captionStyle = remember(video) { document.createElement("style") as HTMLStyleElement }
    var captionScale by remember { mutableStateOf(input.preferences.subtitle_font_scale.toFloat().takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f) }
    var captionBackground by remember(video) { mutableStateOf(input.preferences.subtitle_background_color) }
    val tracks = remember(video) { mutableMapOf<Int, HTMLTrackElement>() }
    val blobs = remember(video) { mutableListOf<String>() }
    var selected by remember(video) { mutableStateOf<String?>(null) }
    var subtitleTouched by remember { mutableStateOf(false) }
    var requestedSubtitle by remember { mutableStateOf<org.viptv.engine.wire.SubtitleCandidate?>(null) }
    var subtitleRequest by remember { mutableStateOf(0L) }
    var audioTracks by remember(video) { mutableStateOf<List<PlaybackTrack>>(emptyList()) }
    var audioLanguage by remember(video) { mutableStateOf<String?>(null) }
    val latestObserve by rememberUpdatedState(observe)
    LaunchedEffect(video, fill) { video.style.objectFit = if (fill) "cover" else "contain" }
    LaunchedEffect(captionStyle, captionScale, captionBackground, input.preferences) {
        val declarations = browserCaptionDeclarations(input.preferences.copy(subtitle_background_color = captionBackground), captionScale)
        captionStyle.textContent = if (declarations.isEmpty()) "" else "#$captionId::cue {$declarations}"
        tracks.values.forEach { liftProviderCues(it, providerCueLine(captionScale)) }
        latestObserve(PlayerFact.Properties(video.volume.toFloat(), video.playbackRate, captionScale))
    }
    val candidates by input.providerSubtitles.collectAsState()
    fun refreshAudio(hls: Hls?) {
        val current = hls?.let { readHlsAudioTracks(it) } ?: emptyList()
        audioLanguage = current.firstOrNull { it.selected }?.language
        audioTracks = current
    }
    fun publishTracks() {
        latestObserve(PlayerFact.Tracks(PlaybackTracks(audio = audioTracks, subtitles = input.providerTracks(selected))))
    }
    LaunchedEffect(video, candidates, audioTracks) { publishTracks() }
    Box(modifier)
    DisposableEffect(video) {
        val container = requireNotNull(document.getElementById("viptv-video-layer") as? HTMLElement)
        video.id = captionId
        container.appendChild(video)
        container.appendChild(captionStyle)
        BrowserPictureInPictureVideo.attach(video)
        lifetime.active = true
        var disposed = false
        var removeHlsErrors: (() -> Unit)? = null
        var removeHlsAudioListeners: (() -> Unit)? = null
        var reportedBuffered: List<BufferedRange>? = null
        fun reportBuffered() {
            if (disposed) return
            val ranges = browserBufferedRanges(video)
            if (ranges != reportedBuffered) { reportedBuffered = ranges; latestObserve(input.mediaBuffered(ranges)) }
        }
        observeBrowserFrame(video) { if (!disposed) {
            latestObserve(input.mediaProgress((video.currentTime * 1000).toLong(), video.duration.takeIf { it.isFinite() }?.let { (it * 1000).toLong() }))
            reportBuffered()
            latestObserve(PlayerFact.Presentation(PresentationProof.BrowserCompositorPresented))
        } }
        video.onloadedmetadata = {
            if (!input.live) video.currentTime = input.positionMillis / 1000.0
            latestObserve(input.mediaProgress((video.currentTime * 1000).toLong(), video.duration.takeIf { it.isFinite() }?.let { (it * 1000).toLong() }))
            reportBuffered()
            null
        }
        video.onprogress = { reportBuffered(); null }
        video.onplay = { latestObserve(PlayerFact.Status("Playing")); null }
        video.onpause = { latestObserve(PlayerFact.Status("Paused")); null }
        video.onwaiting = { latestObserve(PlayerFact.Status("Buffering")); null }
        video.oncanplay = { latestObserve(PlayerFact.Status(if (video.paused) "Paused" else "Playing")); null }
        video.ontimeupdate = { latestObserve(input.mediaProgress((video.currentTime * 1000).toLong(), video.duration.takeIf { it.isFinite() }?.let { (it * 1000).toLong() })); null }
        video.onerror = { _, _, _, _, _ -> latestObserve(PlayerFact.Failed); null }
        video.onended = { latestObserve(PlayerFact.Status("Ended")); null }
        val playlist = input.isHlsPlaylist()
        // Chrome reports native HLS as "maybe", but that path fails on gateway playlists and jumps to a live edge: use MSE first.
        if (playlist && Hls.isSupported()) {
            // A gateway VOD playlist can initially omit ENDLIST: keep the requested VOD origin instead of a live-sync edge.
            hlsController = Hls(hlsPreferences(input.preferences.preferred_audio_language.orEmpty(),
                if ((input.preferences.subtitleMode != "never")) input.preferences.preferred_subtitle_language.orEmpty() else "",
                if (input.live) -1.0 else input.positionMillis.coerceAtLeast(0) / 1000.0)).also {
                val controller = it
                val event = Hls.Events.ERROR
                val listener = listenForFatalHlsError(controller, event) {
                    if (!disposed) latestObserve(PlayerFact.Failed)
                }
                removeHlsErrors = { removeHlsErrorListener(controller, event, listener) }
                it.subtitleDisplay = subtitleModeEnabled(input.preferences.subtitleMode, input.preferences.preferred_audio_language, null)
                val audioUpdated = Hls.Events.AUDIO_TRACKS_UPDATED
                val audioSwitched = Hls.Events.AUDIO_TRACK_SWITCHED
                val audioUpdatedListener = listenForHlsEvent(controller, audioUpdated) { if (!disposed) refreshAudio(controller) }
                val audioSwitchedListener = listenForHlsEvent(controller, audioSwitched) { if (!disposed) refreshAudio(controller) }
                removeHlsAudioListeners = {
                    removeHlsListener(controller, audioUpdated, audioUpdatedListener)
                    removeHlsListener(controller, audioSwitched, audioSwitchedListener)
                }
                refreshAudio(controller)
                it.loadSource(input.uri); it.attachMedia(video)
            }
        } else { video.src = input.uri }
        latestObserve(PlayerFact.Tracks(PlaybackTracks(audio = audioTracks, subtitles = input.providerTracks(null))))
        fun releaseVideo() {
            tracks.values.forEach { track ->
                track.onload = null; track.onerror = null
                track.track.mode = TextTrackMode.DISABLED
            }
            blobs.forEach(::revokeSubtitleBlob)
            blobs.clear(); tracks.clear()
            removeHlsErrors?.invoke(); removeHlsErrors = null
            removeHlsAudioListeners?.invoke(); removeHlsAudioListeners = null
            hlsController?.destroy(); hlsController = null
            video.pause(); video.removeAttribute("src"); video.load()
            container.removeChild(video)
            container.removeChild(captionStyle)
        }
        onDispose {
            disposed = true
            lifetime.active = false; lifetime.playRequest++
            video.onloadedmetadata = null; video.ontimeupdate = null; video.onerror = null; video.onended = null
            video.onprogress = null
            video.onplay = null; video.onpause = null; video.onwaiting = null; video.oncanplay = null
            BrowserPictureInPictureVideo.detach(video, ::releaseVideo)
        }
    }
    LaunchedEffect(hlsController, input, audioLanguage) {
        val hls = hlsController ?: return@LaunchedEffect
        if (input.preferences.subtitleMode == "foreign")
            hls.subtitleDisplay = audioIsForeign(audioLanguage, input.preferences.preferred_audio_language)
    }
    // One effect owns subtitle selection, including cancellation while captions load; the explicit choice survives a seek.
    LaunchedEffect(video, input, candidates, audioLanguage, subtitleTouched, requestedSubtitle, subtitleRequest) {
        val subtitlesOn = subtitleModeEnabled(input.preferences.subtitleMode, input.preferences.preferred_audio_language, audioLanguage)
        val candidate = if (subtitleTouched) requestedSubtitle?.let { matchingProviderSubtitle(it, candidates) }
            else if (subtitlesOn) preferredProviderSubtitle(input, candidates) else null
        val apply = candidate != null || (subtitleTouched && requestedSubtitle == null) || (!subtitleTouched && !subtitlesOn && selected != null)
        if (!apply) return@LaunchedEffect
        val id = candidate?.let { input.providerTrackId(it.id) }
        val chosen = subtitleTouched
        try {
            selected = selectBrowserSubtitle(input, video, id, tracks, blobs, { providerCueLine(captionScale) }, suppressEmbedded = { hlsController?.subtitleDisplay = false }) { cause ->
                input.controlFailed(PlaybackControl.Track, cause, if (chosen) latestObserve else null)
            }
            publishTracks()
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) { input.controlFailed(PlaybackControl.Track, error.controlCause(), if (chosen) latestObserve else null) }
    }
    LaunchedEffect(video, commands) {
        commands.collect { command ->
            try {
                when (command) {
                    is PlayerCommand.Seek -> if (input.remoteSeek != null) input.remoteSeek.invoke(command.positionMillis)
                        else video.currentTime = command.positionMillis.coerceAtLeast(0) / 1000.0
                    is PlayerCommand.Volume -> video.volume = command.value.coerceIn(0f, 1f).toDouble()
                    is PlayerCommand.SubtitleSize -> captionScale = command.value.takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f
                    is PlayerCommand.SubtitleBackground -> captionBackground = command.color ?: "#00000000"
                    is PlayerCommand.SelectTrack -> when (command.kind) {
                        PlaybackTrackKind.Subtitle -> {
                            val candidate = command.id?.let { requireNotNull(input.providerSubtitle(it)) }
                            requestedSubtitle = candidate
                            subtitleTouched = true
                            subtitleRequest++
                        }
                        PlaybackTrackKind.Audio -> if (command.id != null) hlsController?.let { selectHlsAudioTrack(it, command.id) }
                    }
                    is PlayerCommand.Speed -> video.playbackRate = command.value.coerceIn(0.25, 2.0)
                }
                latestObserve(PlayerFact.Properties(video.volume.toFloat(), video.playbackRate, captionScale))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { input.controlFailed(command.control, error.controlCause(), command.failureObserver(latestObserve)) }
        }
    }
    LaunchedEffect(paused, video) {
        val request = ++lifetime.playRequest
        if (paused) video.pause()
        else requestBrowserPlay(video,
            { if (lifetime.active && lifetime.playRequest == request) latestObserve(PlayerFact.Status("Paused")) },
            { if (lifetime.active && lifetime.playRequest == request) latestObserve(PlayerFact.Failed) })
    }
}
