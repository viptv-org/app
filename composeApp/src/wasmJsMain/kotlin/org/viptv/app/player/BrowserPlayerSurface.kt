package org.viptv.app.player

import org.viptv.app.components.DomListeners
import org.viptv.app.connection.subtitleMode
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLVideoElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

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
    val look by rememberUpdatedState(LocalCaptionLook.current ?: captionLook(input.preferences))
    val cover = rememberCaptionCover()
    val tracks = remember(video) { mutableMapOf<Int, BrowserProviderSubtitle>() }
    val gateway = input.gatewaySubtitleLease
    val scope = rememberCoroutineScope()
    val gatewayTiming = remember(input, video) {
        gateway?.let { GatewaySubtitleTiming(scope, input.subtitleSync, it.transport, it.worker) }
    }
    var retainedAudio by remember(video) { mutableStateOf(false) }
    var audioSwitching by remember(video) { mutableStateOf(false) }
    var captionIntervals by remember(video) { mutableStateOf(emptyList<SubtitleCueInterval>()) }
    var selected by remember(video) { mutableStateOf<String?>(null) }
    var subtitleTouched by remember(video) { mutableStateOf(false) }
    var requestedSubtitle by remember(video) { mutableStateOf<org.viptv.engine.wire.SubtitleCandidate?>(null) }
    var requestedRestore by remember(video) { mutableStateOf<Long?>(null) }
    var requestedEmbedded by remember(video) { mutableStateOf<Int?>(null) }
    var embeddedTracks by remember(video) { mutableStateOf<List<PlaybackTrack>>(emptyList()) }
    var subtitleRequest by remember(video) { mutableStateOf(0L) }
    var audioTracks by remember(video) { mutableStateOf<List<PlaybackTrack>>(emptyList()) }
    var audioLanguage by remember(video) { mutableStateOf<String?>(null) }
    val latestObserve by rememberUpdatedState(observe)
    LaunchedEffect(video, fill) { video.style.objectFit = if (fill) "cover" else "contain" }
    LaunchedEffect(captionStyle, look) {
        captionStyle.textContent = "#$captionId::cue {${browserCaptionDeclarations(look)}}"
        latestObserve(PlayerFact.Properties(video.volume.toFloat(), video.playbackRate, look.scale))
    }
    LaunchedEffect(video) { snapshotFlow { browserCueLine(look, cover.covered) }.collect { liftCues(video, it) } }
    val candidates by input.providerSubtitles.collectAsState()
    val automatic by input.automaticSubtitles.collectAsState()
    fun refreshAudio(hls: Hls?) {
        val current = if (hls != null) readHlsAudioTracks(hls)
            else if (input.isHlsPlaylist()) readBrowserAudioTracks(video) else emptyList()
        audioLanguage = current.firstOrNull { it.selected }?.language
        audioTracks = current
    }
    fun activeProvider() = selected?.let { tracks[input.providerTrackId(it)] }
    fun publishTracks() {
        val options = PlaybackTracks(audioTracks, embeddedTracks + input.providerTracks(selected))
        val inspected = gateway?.audio?.takeIf { it.matches(audioTracks) }
        val audio = inspected?.takeIf { retainedAudio && !audioSwitching }
        val activeAudio = audioTracks.singleOrNull { it.selected }
        val audioScope = when {
            activeAudio != null -> "session:browser-hls:${activeAudio.id}:${languageCode(activeAudio.language).orEmpty()}"
            inspected != null -> "session:browser-hls:${inspected.ordinal}:${languageCode(inspected.language).orEmpty()}"
            else -> null
        }
        input.reportTimingTracks(options, audioScope, allowGatewayAudio = !audioSwitching)
        if (gatewayTiming != null) {
            val provider = activeProvider()
            val candidate = candidates.firstOrNull { it.id == selected }
            val proof = provider?.proof?.takeIf {
                candidate != null && gatewayCaptionEligible(candidate.label, forced = false, cueText = it.sample,
                    audioLanguage = activeAudio?.language ?: inspected?.language)
            }
            val intervals = proof?.intervals.orEmpty()
            if (intervals !== captionIntervals) {
                captionIntervals = intervals
                selected?.let { input.providerCueTiming(it, intervals) }
            }
            val selection = if (audio != null && candidate != null && proof != null && provider.canonicalVtt != null)
                GatewayCaptionSelection(candidate.id, provider.canonicalVtt, "${audio.ordinal}:${audio.language.orEmpty()}")
            else null
            gatewayTiming.select(selection, audioAvailable = audio != null)
        }
        input.offsets.supports(audio = false, subtitles = options.subtitles.any { it.selected })
        latestObserve(PlayerFact.Tracks(options))
    }
    fun retime() {
        renderBrowserSubtitleTiming(input.subtitleSync, video, activeProvider()?.element, input.timelineOffsetMillis)
        liftCues(video, browserCueLine(look, cover.covered))
    }
    LaunchedEffect(video, candidates, audioTracks, embeddedTracks, retainedAudio, audioSwitching) { publishTracks() }
    LaunchedEffect(input, video) { input.monitorTimingRequests(this); input.subtitleSync.requests.collectLatest { retime() } }
    LaunchedEffect(gatewayTiming) {
        if (gatewayTiming != null) input.subtitleSync.ui.map { it.availability }.distinctUntilChanged().collectLatest {
            if (it == SubtitleSyncAvailability.Accepted) retime()
        }
    }
    Box(modifier.then(cover.modifier))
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
        var nativeHlsActive = false
        var nativeFallbackTried = false
        var desiredStartMillis = input.positionMillis
        var reportedBuffered: List<BufferedRange>? = null
        val mseAvailable = runCatching { Hls.isSupported() }.getOrDefault(false)
        fun reportFailure() {
            gatewayTiming?.select(null)
            retainedAudio = false
            latestObserve(PlayerFact.Failed)
        }
        fun reportWork(ranges: List<BufferedRange>) = latestObserve(bufferedWork(ranges, (video.currentTime * 1000).toLong()))
        fun reportBuffered() {
            if (disposed) return
            val ranges = browserBufferedRanges(video)
            if (ranges != reportedBuffered) { reportedBuffered = ranges; latestObserve(input.mediaBuffered(ranges)); reportWork(ranges) }
        }
        observeBrowserFrame(video) { if (!disposed) {
            latestObserve(input.mediaProgress((video.currentTime * 1000).toLong(), video.duration.takeIf { it.isFinite() }?.let { (it * 1000).toLong() }))
            reportBuffered()
            latestObserve(PlayerFact.Presentation(PresentationProof.BrowserCompositorPresented))
        } }
        val listeners = DomListeners()
        fun refreshTextTracks() { embeddedTracks = readBrowserEmbeddedTracks(video); retime() }
        listeners.on(video.textTracks, "addtrack") { refreshTextTracks() }
        listeners.on(video.textTracks, "removetrack") { refreshTextTracks() }
        listeners.on(video.textTracks, "change") { refreshTextTracks() }
        listeners.on(video, "seeking") { input.subtitleSync.discontinuity() }
        listeners.on(video, "loadedmetadata") {
            if (!input.live) video.currentTime = desiredStartMillis / 1000.0
            latestObserve(input.mediaProgress((video.currentTime * 1000).toLong(), video.duration.takeIf { it.isFinite() }?.let { (it * 1000).toLong() }))
            reportBuffered()
            refreshTextTracks()
            refreshAudio(hlsController)
        }
        listeners.on(video, "progress") { reportBuffered() }
        listeners.on(video, "play") { latestObserve(PlayerFact.Status("Playing")) }
        listeners.on(video, "pause") { latestObserve(PlayerFact.Status("Paused")) }
        listeners.on(video, "waiting") { latestObserve(PlayerFact.Status("Buffering")); reportWork(browserBufferedRanges(video)) }
        listeners.on(video, "canplay") {
            refreshAudio(hlsController)
            latestObserve(PlayerFact.Status(if (video.paused) "Paused" else "Playing"))
        }
        listeners.on(video, "timeupdate") {
            latestObserve(input.mediaProgress((video.currentTime * 1000).toLong(), video.duration.takeIf { it.isFinite() }?.let { (it * 1000).toLong() }))
            val timing = input.subtitleSync.ui.value
            if (!video.paused && (timing.automatic || timing.manual || timing.applying)) retime()
        }
        fun startMse(): Boolean {
            if (!mseAvailable) return false
            val controller = Hls(hlsPreferences(input.preferences.preferred_audio_language.orEmpty(),
                if ((input.preferences.subtitleMode != "never")) input.preferences.preferred_subtitle_language.orEmpty() else "",
                if (input.live) -1.0 else desiredStartMillis.coerceAtLeast(0) / 1000.0))
            hlsController = controller
            val event = Hls.Events.ERROR
            val listener = listenForFatalHlsError(controller, event) {
                if (!disposed) reportFailure()
            }
            removeHlsErrors = { removeHlsErrorListener(controller, event, listener) }
            controller.subtitleDisplay = subtitleModeEnabled(input.automaticSubtitles.value.subtitleMode, input.preferences.preferred_audio_language, null)
            val audioUpdated = Hls.Events.AUDIO_TRACKS_UPDATED
            val audioSwitched = Hls.Events.AUDIO_TRACK_SWITCHED
            val audioUpdatedListener = listenForHlsEvent(controller, audioUpdated) { if (!disposed) refreshAudio(controller) }
            val audioSwitchedListener = listenForHlsEvent(controller, audioSwitched) {
                if (!disposed) { refreshAudio(controller); audioSwitching = false }
            }
            val audioSwitchingEvent = Hls.Events.AUDIO_TRACK_SWITCHING
            val switchingListener = listenForHlsEvent(controller, audioSwitchingEvent) {
                if (!disposed) {
                    audioSwitching = true
                    gatewayTiming?.select(null)
                }
            }
            val levelLoaded = Hls.Events.LEVEL_LOADED
            val levelListener = if (gatewayTiming == null) null else listenForRetainedHlsAudio(controller, levelLoaded) {
                if (!disposed) {
                    retainedAudio = it
                    if (!it) gatewayTiming.select(null)
                }
            }
            removeHlsAudioListeners = {
                removeHlsListener(controller, audioUpdated, audioUpdatedListener)
                removeHlsListener(controller, audioSwitched, audioSwitchedListener)
                removeHlsListener(controller, audioSwitchingEvent, switchingListener)
                levelListener?.let { removeHlsListener(controller, levelLoaded, it) }
            }
            refreshAudio(controller)
            controller.loadSource(input.uri); controller.attachMedia(video)
            return true
        }
        fun tearDownHls() {
            removeHlsErrors?.invoke(); removeHlsErrors = null
            removeHlsAudioListeners?.invoke(); removeHlsAudioListeners = null
            hlsController?.destroy(); hlsController = null
        }
        listeners.on(video, "error") {
            if (!disposed) {
                if (nativeHlsActive && !nativeFallbackTried && mseAvailable) {
                    nativeFallbackTried = true
                    nativeHlsActive = false
                    desiredStartMillis = if (input.live) input.positionMillis
                        else video.currentTime.takeIf { it.isFinite() && it > 0 }?.let { (it * 1000).toLong() } ?: desiredStartMillis
                    if (!startMse()) reportFailure()
                } else {
                    reportFailure()
                }
            }
        }
        listeners.on(video, "ended") { latestObserve(PlayerFact.Status("Ended")) }
        val playlist = input.isHlsPlaylist()
        if (playlist) {
            val nativeHlsSupported = runCatching { browserNativeHlsSupported(video) }.getOrDefault(false)
            val chromium = runCatching { isChromiumBrowser(window.navigator.userAgent) }.getOrDefault(false)
            when (browserHlsEngine(mseAvailable, nativeHlsSupported, chromium)) {
                BrowserHlsEngine.Mse -> if (!startMse()) {
                    nativeHlsActive = true
                    video.src = input.uri
                }
                BrowserHlsEngine.Native -> {
                    nativeHlsActive = true
                    video.src = input.uri
                }
            }
        } else { video.src = input.uri }
        latestObserve(PlayerFact.Tracks(PlaybackTracks(audio = audioTracks, subtitles = input.providerTracks(null))))
        fun releaseVideo() {
            tracks.values.forEach { it.element.remove() }
            tracks.clear()
            tearDownHls()
            video.pause(); video.removeAttribute("src"); video.load()
            container.removeChild(video)
            container.removeChild(captionStyle)
        }
        onDispose {
            disposed = true
            lifetime.active = false; lifetime.playRequest++
            listeners.clear()
            gatewayTiming?.select(null)
            BrowserPictureInPictureVideo.detach(video, ::releaseVideo)
        }
    }
    LaunchedEffect(hlsController, input, audioLanguage, automatic) {
        val hls = hlsController ?: return@LaunchedEffect
        if (!subtitleTouched) hls.subtitleDisplay = subtitleModeEnabled(automatic.subtitleMode, automatic.preferred_audio_language, audioLanguage)
    }
    LaunchedEffect(video, hlsController, input, candidates, audioLanguage, automatic, subtitleTouched, requestedSubtitle, requestedEmbedded, subtitleRequest) {
        val subtitlesOn = subtitleModeEnabled(automatic.subtitleMode, automatic.preferred_audio_language, audioLanguage)
        val candidate = if (subtitleTouched) requestedSubtitle?.let { matchingProviderSubtitle(it, candidates) }
            else if (subtitlesOn && embeddedTracks.none { it.selected }) preferredProviderSubtitle(input, candidates) else null
        if (!subtitleTouched && candidate == null && (subtitlesOn || selected == null)) return@LaunchedEffect
        val restoration = requestedRestore
        if (!input.permitsProviderRestore(restoration, candidate?.id)) return@LaunchedEffect
        try {
            val id = candidate?.let { input.providerTrackId(it.id) }
            val chosen = id?.let { tracks[it] ?: loadBrowserSubtitle(input, video, it, restoration).also { provider -> tracks[it] = provider } }
            if (subtitleTouched && requestedSubtitle != null) requireNotNull(chosen)
            if (!input.permitsProviderRestore(restoration, candidate?.id)) return@LaunchedEffect
            check(selectBrowserSubtitle(video, chosen?.element, requestedEmbedded ?: -1, hlsController))
            selected = candidate?.id
            if (tracks.size > 4) {
                val stale = tracks.keys.first { it != id }
                tracks.remove(stale)?.element?.remove()
            }
            embeddedTracks = readBrowserEmbeddedTracks(video)
            publishTracks()
            retime()
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) { input.controlFailed(PlaybackControl.Track, error.controlCause(), if (subtitleTouched) latestObserve else null) }
    }
    LaunchedEffect(video, commands) {
        commands.collect { command ->
            try {
                when (command) {
                    is PlayerCommand.Seek -> if (input.remoteSeek != null) input.remoteSeek.invoke(command.positionMillis)
                        else video.currentTime = command.positionMillis.coerceAtLeast(0) / 1000.0
                    is PlayerCommand.Volume -> video.volume = command.value.coerceIn(0f, 1f).toDouble()
                    is PlayerCommand.SelectTrack -> when (command.kind) {
                        PlaybackTrackKind.Subtitle -> {
                            requestedSubtitle = command.id?.takeIf { it < 0 }?.let { requireNotNull(input.providerSubtitle(it)) }
                            requestedEmbedded = command.id?.takeIf { it >= 0 }
                            requestedRestore = command.providerRestore
                            subtitleTouched = true
                            subtitleRequest++
                        }
                        PlaybackTrackKind.Audio -> if (command.id != null) {
                            val hls = hlsController
                            if (hls != null) selectHlsAudioTrack(hls, command.id)
                            else {
                                audioSwitching = true
                                gatewayTiming?.select(null)
                                try {
                                    check(selectBrowserAudioTrack(video, command.id))
                                    refreshAudio(null)
                                } finally { audioSwitching = false }
                            }
                        }
                    }
                    is PlayerCommand.Speed -> video.playbackRate = command.value.coerceIn(0.25, 2.0)
                }
                latestObserve(PlayerFact.Properties(video.volume.toFloat(), video.playbackRate, look.scale))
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
