package org.viptv.app.player

import org.viptv.app.components.DomListeners
import org.viptv.app.connection.subtitleMode
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import kotlinx.browser.document
import org.w3c.dom.HTMLVideoElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private var nextCaptionStyle = 0
private class BrowserVideoLifetime(val element: BrowserVideoElement) { var active = false; var playRequest = 0L }

@OptIn(ExperimentalComposeUiApi::class, kotlin.js.ExperimentalWasmJsInterop::class)
@Composable
actual fun PlayerSurface(input: PlaybackInput, paused: Boolean, fill: Boolean, modifier: Modifier, observe: (PlayerFact) -> Unit, commands: kotlinx.coroutines.flow.Flow<PlayerCommand>) {
    val offersAirPlay = remember { browserOffersAirPlay() }
    val airPlay = LocalPlayerAirPlay.current?.takeIf { offersAirPlay }
    val lifetime = remember(input.id) { BrowserVideoLifetime(airPlay?.keptElement() as? BrowserVideoElement
        ?: BrowserVideoElement(document.createElement("video") as HTMLVideoElement)) }
    val video = remember(lifetime) { lifetime.element.video.apply {
        controls = false
        preload = "auto"
        volume = input.initialVolume.coerceIn(0f, 1f).toDouble()
        playAtSpeed(input.chosenSpeed)
        style.width = "100%"; style.height = "100%"; style.objectFit = if (fill) "cover" else "contain"
        setAttribute("playsinline", "")
    } }
    var hlsController by remember(lifetime) { mutableStateOf<Hls?>(null) }
    val captionId = remember(lifetime) { "viptv-caption-${++nextCaptionStyle}" }
    val captionStyle = remember(lifetime) { document.createElement("style") as HTMLStyleElement }
    val look by rememberUpdatedState(LocalCaptionLook.current ?: captionLook(input.preferences))
    val cover = rememberCaptionCover()
    val tracks = remember(lifetime) { mutableMapOf<Int, BrowserProviderSubtitle>() }
    val gateway = input.gatewaySubtitleLease
    val scope = rememberCoroutineScope()
    val gatewayTiming = remember(input, lifetime) {
        gateway?.let { GatewaySubtitleTiming(scope, input.subtitleSync, it.transport, it.worker) }
    }
    var retainedAudio by remember(lifetime) { mutableStateOf(false) }
    var audioSwitching by remember(lifetime) { mutableStateOf(false) }
    var captionIntervals by remember(lifetime) { mutableStateOf(emptyList<SubtitleCueInterval>()) }
    var selected by remember(lifetime) { mutableStateOf<String?>(null) }
    var subtitleTouched by remember(lifetime) { mutableStateOf(false) }
    var requestedSubtitle by remember(lifetime) { mutableStateOf<org.viptv.engine.wire.SubtitleCandidate?>(null) }
    var requestedRestore by remember(lifetime) { mutableStateOf<Long?>(null) }
    var requestedEmbedded by remember(lifetime) { mutableStateOf<Int?>(null) }
    var embeddedTracks by remember(lifetime) { mutableStateOf<List<PlaybackTrack>>(emptyList()) }
    var subtitleRequest by remember(lifetime) { mutableStateOf(0L) }
    var audioTracks by remember(lifetime) { mutableStateOf<List<PlaybackTrack>>(emptyList()) }
    var audioLanguage by remember(lifetime) { mutableStateOf<String?>(null) }
    var carriesTracks by remember(lifetime) { mutableStateOf(false) }
    var carriedSubtitle by remember(lifetime) { mutableStateOf<PlaybackTrack?>(null) }
    var carriedAudio by remember(lifetime) { mutableStateOf<PlaybackTrack?>(null) }
    val latestObserve by rememberUpdatedState(observe)
    val latestPaused by rememberUpdatedState(paused)
    LaunchedEffect(lifetime, fill) { video.style.objectFit = if (fill) "cover" else "contain" }
    LaunchedEffect(captionStyle, look) {
        captionStyle.textContent = "#$captionId::cue {${browserCaptionDeclarations(look)}}"
        latestObserve(PlayerFact.Properties(video.volume.toFloat(), video.playbackRate, look.scale))
    }
    LaunchedEffect(lifetime) { snapshotFlow { browserCueLine(look, cover.covered) }.collect { liftCues(video, it) } }
    val candidates by input.providerSubtitles.collectAsState()
    val automatic by input.automaticSubtitles.collectAsState()
    fun selectAudio(id: Int) {
        val hls = hlsController
        if (hls != null) selectHlsAudioTrack(hls, id) else if (carriesTracks) selectNativeAudioTrack(video, id)
    }
    fun refreshAudio(hls: Hls?) {
        val current = hls?.let { readHlsAudioTracks(it) } ?: if (carriesTracks) readNativeAudioTracks(video) else emptyList()
        audioLanguage = current.firstOrNull { it.selected }?.language
        audioTracks = current
    }
    fun placeAudio(hls: Hls?) {
        refreshAudio(hls)
        if (carriesTracks) audioTracks.like(carriedAudio)?.takeIf { !it.selected }?.let { selectAudio(it.id) }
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
    LaunchedEffect(lifetime, candidates, audioTracks, embeddedTracks, retainedAudio, audioSwitching) { publishTracks() }
    LaunchedEffect(input, lifetime) { input.monitorTimingRequests(this); input.subtitleSync.requests.collectLatest { retime() } }
    LaunchedEffect(gatewayTiming) {
        if (gatewayTiming != null) input.subtitleSync.ui.map { it.availability }.distinctUntilChanged().collectLatest {
            if (it == SubtitleSyncAvailability.Accepted) retime()
        }
    }
    fun play() {
        val request = ++lifetime.playRequest
        requestBrowserPlay(video,
            { if (lifetime.active && lifetime.playRequest == request) latestObserve(PlayerFact.Status("Paused")) },
            { if (lifetime.active && lifetime.playRequest == request && airPlay?.failed() != true) latestObserve(PlayerFact.Failed) })
    }
    Box(modifier.then(cover.modifier))
    DisposableEffect(lifetime) {
        val container = requireNotNull(document.getElementById("viptv-video-layer") as? HTMLElement)
        video.id = captionId
        if (video.parentNode == null) container.appendChild(video)
        container.appendChild(captionStyle)
        BrowserPictureInPictureVideo.attach(video)
        lifetime.active = true
        var disposed = false
        var opened = false
        var tracksPlaced = false
        var removeHlsErrors: (() -> Unit)? = null
        var removeHlsAudioListeners: (() -> Unit)? = null
        var reportedBuffered: List<BufferedRange>? = null
        val sourceEnd = BrowserSourceEnd(input, onTv = { airPlay?.active == true })
        fun positionMillis() = (video.currentTime * 1000).toLong()
        fun durationMillis() = video.duration.takeIf { it.isFinite() }?.let { (it * 1000).toLong() }
        fun reportFailure() {
            gatewayTiming?.select(null)
            retainedAudio = false
            latestObserve(PlayerFact.Failed)
        }
        fun reportWork(ranges: List<BufferedRange>) = latestObserve(bufferedWork(ranges, positionMillis()))
        fun reportBuffered() {
            if (disposed) return
            val ranges = browserBufferedRanges(video)
            if (ranges != reportedBuffered) { reportedBuffered = ranges; latestObserve(input.mediaBuffered(ranges)); reportWork(ranges) }
        }
        fun reportPause() { if (airPlay?.reportsPause() != false) sourceEnd.paused(video.ended)?.let(latestObserve) }
        fun reportProgress() {
            if (airPlay?.reports() == false) return
            sourceEnd.progress(positionMillis(), durationMillis(), video.ended)?.let(latestObserve)
        }
        fun present() {
            if (disposed || airPlay?.reports() == false) return
            reportProgress()
            reportBuffered()
            latestObserve(PlayerFact.Presentation(PresentationProof.BrowserCompositorPresented))
        }
        observeBrowserFrame(video) { present() }
        fun stopHls() {
            removeHlsErrors?.invoke(); removeHlsErrors = null
            removeHlsAudioListeners?.invoke(); removeHlsAudioListeners = null
            hlsController?.destroy(); hlsController = null
        }
        fun carryTracks() {
            if (tracksPlaced || !carriesTracks) {
                carriedSubtitle = embeddedTracks.firstOrNull { it.selected }
                carriedAudio = audioTracks.firstOrNull { it.selected }
            }
            carriesTracks = true
            requestedEmbedded = null
            tracksPlaced = false
            opened = false
        }
        fun placeSubtitle() {
            if (!carriesTracks) return
            val embedded = readBrowserEmbeddedTracks(video).like(carriedSubtitle)
            if (selectBrowserSubtitle(video, activeProvider()?.element, embedded?.id ?: -1, hlsController) && subtitleTouched)
                requestedEmbedded = embedded?.id
        }
        val listeners = DomListeners()
        fun refreshTextTracks() { embeddedTracks = readBrowserEmbeddedTracks(video); retime() }
        listeners.on(video.textTracks, "addtrack") { placeSubtitle(); refreshTextTracks() }
        listeners.on(video.textTracks, "removetrack") { refreshTextTracks() }
        listeners.on(video.textTracks, "change") { refreshTextTracks() }
        listeners.on(video, "seeking") { sourceEnd.sought(positionMillis()); input.subtitleSync.discontinuity() }
        listeners.on(video, "loadedmetadata") {
            opened = true
            sourceEnd.loaded(durationMillis())
            if (!input.live) video.currentTime = (airPlay?.landingMillis ?: input.positionMillis) / 1000.0
            reportProgress()
            reportBuffered()
            if (hlsController == null && carriesTracks) placeAudio(null)
            placeSubtitle()
            refreshTextTracks()
        }
        listeners.on(video, "progress") { reportBuffered() }
        listeners.on(video, "play") { latestObserve(PlayerFact.Status("Playing")) }
        listeners.on(video, "pause") { reportPause() }
        listeners.on(video, "waiting") { latestObserve(PlayerFact.Status("Buffering")); reportWork(browserBufferedRanges(video)) }
        listeners.on(video, "canplay") { if (video.paused) reportPause() else latestObserve(PlayerFact.Status("Playing")) }
        listeners.on(video, "timeupdate") {
            reportProgress()
            val timing = input.subtitleSync.ui.value
            if (!video.paused && (timing.automatic || timing.manual || timing.applying)) retime()
        }
        listeners.on(video, "error") { if (airPlay?.failed() != true) reportFailure() }
        listeners.on(video, "ended") {
            val fact = sourceEnd.ended()
            if (fact == PlayerFact.Failed) reportFailure() else latestObserve(fact)
        }
        fun startHls(startMillis: Long) {
            // A gateway VOD playlist can initially omit ENDLIST: keep the requested VOD origin instead of a live-sync edge.
            hlsController = Hls(hlsPreferences(input.preferences.preferred_audio_language.orEmpty(),
                if ((input.preferences.subtitleMode != "never")) input.preferences.preferred_subtitle_language.orEmpty() else "",
                if (input.live) -1.0 else startMillis.coerceAtLeast(0) / 1000.0)).also {
                val controller = it
                val event = Hls.Events.ERROR
                val listener = listenForFatalHlsError(controller, event) {
                    if (!disposed) reportFailure()
                }
                removeHlsErrors = { removeHlsErrorListener(controller, event, listener) }
                it.subtitleDisplay = subtitleModeEnabled(input.automaticSubtitles.value.subtitleMode, input.preferences.preferred_audio_language, null)
                val audioUpdated = Hls.Events.AUDIO_TRACKS_UPDATED
                val audioSwitched = Hls.Events.AUDIO_TRACK_SWITCHED
                val audioUpdatedListener = listenForHlsEvent(controller, audioUpdated) { if (!disposed) placeAudio(controller) }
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
                val buffersCreated = Hls.Events.BUFFER_CREATED
                val soundOnlyListener = listenForSoundOnlyStart(controller, buffersCreated, video) { present() }
                removeHlsAudioListeners = {
                    removeHlsListener(controller, buffersCreated, soundOnlyListener)
                    removeHlsListener(controller, audioUpdated, audioUpdatedListener)
                    removeHlsListener(controller, audioSwitched, audioSwitchedListener)
                    removeHlsListener(controller, audioSwitchingEvent, switchingListener)
                    levelListener?.let { removeHlsListener(controller, levelLoaded, it) }
                }
                refreshAudio(controller)
                it.loadSource(input.uri); it.attachMedia(video)
            }
        }
        // Chrome reports native HLS as "maybe", but that path fails on gateway playlists and jumps to a live edge: use MSE first.
        val viaHls = input.isHlsPlaylist() && Hls.isSupported()
        val onTv = airPlay != null && airPlay.mount(lifetime.element, object : AirPlayVideo {
            override val playsHls = viaHls
            override val live = input.live
            override val reopens = input.remoteSeek != null
            override val wireless get() = playsOnAirPlay(video)
            override val settled get() = opened && !video.seeking && video.readyState >= 2
            override val placeMillis get() = if (opened) positionMillis() else input.positionMillis
            override val lengthMillis get() = durationMillis()
            override fun canSeek(placeMillis: Long) = browserCanSeek(video, placeMillis / 1000.0)
            override fun choose() = showAirPlayPicker(video)
            override fun loadNative() {
                carryTracks()
                gatewayTiming?.select(null)
                retainedAudio = false; audioSwitching = false
                stopHls()
                video.src = input.uri
                if (!latestPaused) play()
            }
            override fun loadHls(placeMillis: Long) {
                carryTracks()
                startHls(placeMillis)
                if (!latestPaused) play()
            }
            override fun resume() { if (!latestPaused) play() }
            override fun reopen(placeMillis: Long) { input.remoteSeek?.invoke(placeMillis + input.timelineOffsetMillis.coerceAtLeast(0)) }
            override fun landed() {
                tracksPlaced = true
                if (carriesTracks && embeddedTracks.none { it.selected }) carriedSubtitle = null
                present()
            }
            override fun fail() = reportFailure()
        }, paused)
        if (airPlay != null) {
            lifetime.element.follow(airPlay)
            nativeAudioTrackList(video)?.let { list ->
                listeners.on(list, "addtrack") { if (hlsController == null && carriesTracks) placeAudio(null) }
                listeners.on(list, "change") { if (hlsController == null && carriesTracks) refreshAudio(null) }
            }
        }
        if (onTv) {
            carriesTracks = true
            carriedSubtitle = lifetime.element.subtitle
            carriedAudio = lifetime.element.audio
        }
        if (viaHls && !onTv) startHls(input.positionMillis) else video.src = input.uri
        latestObserve(PlayerFact.Tracks(PlaybackTracks(audio = audioTracks, subtitles = input.providerTracks(null))))
        fun releaseInput() {
            tracks.values.forEach { it.element.remove() }
            tracks.clear()
            stopHls()
            container.removeChild(captionStyle)
        }
        onDispose {
            disposed = true
            lifetime.active = false; lifetime.playRequest++
            listeners.clear()
            gatewayTiming?.select(null)
            if (airPlay?.unmount(lifetime.element) == true) {
                carryTracks()
                lifetime.element.subtitle = carriedSubtitle
                lifetime.element.audio = carriedAudio
                releaseInput()
                video.pause()
            } else {
                lifetime.element.leaveRoute()
                BrowserPictureInPictureVideo.detach(video) { releaseInput(); lifetime.element.release() }
            }
        }
    }
    LaunchedEffect(hlsController, input, audioLanguage, automatic) {
        val hls = hlsController ?: return@LaunchedEffect
        if (!subtitleTouched) hls.subtitleDisplay = subtitleModeEnabled(automatic.subtitleMode, automatic.preferred_audio_language, audioLanguage)
    }
    LaunchedEffect(lifetime, input, candidates, audioLanguage, automatic, subtitleTouched, requestedSubtitle, requestedEmbedded, subtitleRequest, carriedSubtitle) {
        val subtitlesOn = subtitleModeEnabled(automatic.subtitleMode, automatic.preferred_audio_language, audioLanguage)
        val candidate = if (subtitleTouched) requestedSubtitle?.let { matchingProviderSubtitle(it, candidates) }
            else if (subtitlesOn && embeddedTracks.none { it.selected } && carriedSubtitle == null) preferredProviderSubtitle(input, candidates) else null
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
    LaunchedEffect(lifetime, commands) {
        commands.collect { command ->
            try {
                when (command) {
                    is PlayerCommand.Seek -> if (airPlay?.seeks(command.positionMillis - input.timelineOffsetMillis.coerceAtLeast(0)) == true)
                            video.currentTime = input.mediaSeekPosition(command.positionMillis) / 1000.0
                        else if (input.remoteSeek != null) input.remoteSeek.invoke(command.positionMillis)
                        else video.currentTime = command.positionMillis.coerceAtLeast(0) / 1000.0
                    is PlayerCommand.Volume -> video.volume = command.value.coerceIn(0f, 1f).toDouble()
                    is PlayerCommand.SelectTrack -> when (command.kind) {
                        PlaybackTrackKind.Subtitle -> {
                            requestedSubtitle = command.id?.takeIf { it < 0 }?.let { requireNotNull(input.providerSubtitle(it)) }
                            requestedEmbedded = command.id?.takeIf { it >= 0 }
                            if (carriesTracks) carriedSubtitle = embeddedTracks.firstOrNull { it.id == requestedEmbedded }
                            requestedRestore = command.providerRestore
                            subtitleTouched = true
                            subtitleRequest++
                        }
                        PlaybackTrackKind.Audio -> if (command.id != null) {
                            if (carriesTracks) carriedAudio = audioTracks.firstOrNull { it.id == command.id }
                            selectAudio(command.id)
                        }
                    }
                    is PlayerCommand.Speed -> video.playAtSpeed(command.value)
                }
                latestObserve(PlayerFact.Properties(video.volume.toFloat(), video.playbackRate, look.scale))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { input.controlFailed(command.control, error.controlCause(), command.failureObserver(latestObserve)) }
        }
    }
    LaunchedEffect(paused, lifetime) {
        val reopening = airPlay?.follow(paused) == true
        if (paused) { lifetime.playRequest++; video.pause() } else if (!reopening) play()
    }
    LaunchedEffect(airPlay?.phase, lifetime) {
        while (airPlay != null && airPlay.phase != AirPlayPhase.Off) {
            delay(AIRPLAY_TICK_MILLIS)
            airPlay.tick(AIRPLAY_TICK_MILLIS)
        }
    }
}
