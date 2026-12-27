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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private var nextCaptionStyle = 0

private class BrowserVideoLifetime { var active = false; var playRequest = 0L }

private class BrowserHlsHandles {
    var removeErrors: (() -> Unit)? = null
    var removeAudio: (() -> Unit)? = null
    fun clear() {
        removeErrors?.invoke(); removeErrors = null
        removeAudio?.invoke(); removeAudio = null
    }
}

private class BrowserProgressMark(var titleMillis: Long)

@OptIn(ExperimentalComposeUiApi::class, kotlin.js.ExperimentalWasmJsInterop::class)
@Composable
actual fun PlayerSurface(input: PlaybackInput, paused: Boolean, fill: Boolean, modifier: Modifier, observe: (PlayerFact) -> Unit, commands: kotlinx.coroutines.flow.Flow<PlayerCommand>) {
    val latestInput by rememberUpdatedState(input)
    val latestPaused by rememberUpdatedState(paused)
    val latestObserve by rememberUpdatedState(observe)
    val airPlayUi = LocalPlayerAirPlay.current
    val elementLifetime = remember { BrowserElementLifetime() }
    val videoKey = elementLifetime.keyFor(input.id)
    val latestVideoKey by rememberUpdatedState(videoKey)
    SideEffect { elementLifetime.forInput(input.id) }
    val video = remember(videoKey) { (document.createElement("video") as HTMLVideoElement).apply {
        controls = false
        preload = "auto"
        volume = input.initialVolume.coerceIn(0f, 1f).toDouble()
        playAtSpeed(input.chosenSpeed)
        style.width = "100%"; style.height = "100%"; style.objectFit = if (fill) "cover" else "contain"
        setAttribute("playsinline", "")
    } }
    val airPlay = remember(video) { BrowserAirPlay() }
    val hlsHandles = remember(video) { BrowserHlsHandles() }
    val playLifetime = remember(video) { BrowserVideoLifetime() }
    var hlsController by remember(video) { mutableStateOf<Hls?>(null) }
    val captionId = remember(video) { "viptv-caption-${++nextCaptionStyle}" }
    val captionStyle = remember(video) { document.createElement("style") as HTMLStyleElement }
    val look by rememberUpdatedState(LocalCaptionLook.current ?: captionLook(input.preferences))
    val cover = rememberCaptionCover()
    val tracks = remember(video) { mutableMapOf<Int, BrowserProviderSubtitle>() }
    val gateway = input.gatewaySubtitleLease
    val latestGateway by rememberUpdatedState(gateway)
    val scope = rememberCoroutineScope()
    val gatewayTiming = remember(input, video) {
        gateway?.let { GatewaySubtitleTiming(scope, input.subtitleSync, it.transport, it.worker) }
    }
    val latestGatewayTiming by rememberUpdatedState(gatewayTiming)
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
    var reportedBuffered by remember(video) { mutableStateOf<List<BufferedRange>?>(null) }
    val progressMark = remember(video) { BrowserProgressMark(input.positionMillis + input.timelineOffsetMillis) }
    var pendingNativeStart by remember(video) { mutableStateOf<Long?>(null) }
    var nativeCarry by remember(video) { mutableStateOf<AirPlayCarry?>(null) }
    var nativeStartPending by remember(video) { mutableStateOf(false) }
    var nativeApplied by remember(video) { mutableStateOf(false) }
    var reopenedInputId by remember(video) { mutableStateOf<String?>(null) }
    var pendingHlsSubtitle by remember(video) { mutableStateOf<AirPlaySubtitle?>(null) }
    var nativeSubtitlePending by remember(video) { mutableStateOf<AirPlaySubtitle?>(null) }
    var targetDisabledForReturn by remember(video) { mutableStateOf(false) }
    val candidates by input.providerSubtitles.collectAsState()
    val latestCandidates by rememberUpdatedState(candidates)
    val automatic by input.automaticSubtitles.collectAsState()
    val latestAutomatic by rememberUpdatedState(automatic)

    fun destroyHls() {
        hlsHandles.clear()
        val controller = hlsController
        hlsController = null
        controller?.destroy()
    }

    fun currentAudio(): AirPlayAudio {
        val active = audioTracks.firstOrNull { it.selected }
        if (active != null) return AirPlayAudio(active.language, active.name ?: active.label)
        return AirPlayAudio(latestInput.selectedAudioLanguage, null)
    }

    fun currentSubtitle(): AirPlaySubtitle {
        val providerId = selected
        if (providerId != null) {
            val candidate = latestCandidates.firstOrNull { it.id == providerId }
            return AirPlaySubtitle(AirPlaySubtitleMode.Provider, candidate?.language, candidate?.label, providerId)
        }
        val embedded = embeddedTracks.firstOrNull { it.selected }
        if (embedded != null) return AirPlaySubtitle(AirPlaySubtitleMode.Playlist, embedded.language, embedded.name ?: embedded.label)
        return AirPlaySubtitle(AirPlaySubtitleMode.Off)
    }

    fun currentCarry(): AirPlayCarry = AirPlayCarry(
        placeMillis = if (latestInput.live) null else progressMark.titleMillis,
        paused = video.paused,
        speed = video.playbackRate.takeIf { it > 0.0 } ?: latestInput.chosenSpeed,
        volume = video.volume.toFloat(),
        muted = video.muted,
        audio = currentAudio(),
        subtitle = currentSubtitle(),
    )

    fun refreshAudio(hls: Hls?) {
        val current = hls?.let { readHlsAudioTracks(it) } ?: readNativeAudioTracks(video)
        audioLanguage = current.firstOrNull { it.selected }?.language ?: if (hls == null) latestInput.selectedAudioLanguage else null
        audioTracks = current
    }

    fun activeProvider() = selected?.let { id ->
        runCatching { latestInput.providerTrackId(id) }.getOrNull()?.let { tracks[it] }
    }

    fun publishTracks() {
        val inputNow = latestInput
        val options = PlaybackTracks(audioTracks, embeddedTracks + inputNow.providerTracks(selected))
        val gatewayNow = latestGatewayTiming
        val inspected = latestGateway?.audio?.takeIf { it.matches(audioTracks) }
        val audio = inspected?.takeIf { retainedAudio && !audioSwitching }
        val activeAudio = audioTracks.singleOrNull { it.selected }
        val audioScope = when {
            activeAudio != null -> "session:browser-hls:${activeAudio.id}:${languageCode(activeAudio.language).orEmpty()}"
            inspected != null -> "session:browser-hls:${inspected.ordinal}:${languageCode(inspected.language).orEmpty()}"
            else -> null
        }
        inputNow.reportTimingTracks(options, audioScope, allowGatewayAudio = !audioSwitching)
        if (gatewayNow != null) {
            val provider = activeProvider()
            val candidate = latestCandidates.firstOrNull { it.id == selected }
            val proof = provider?.proof?.takeIf {
                candidate != null && gatewayCaptionEligible(candidate.label, forced = false, cueText = it.sample,
                    audioLanguage = activeAudio?.language ?: inspected?.language)
            }
            val intervals = proof?.intervals.orEmpty()
            if (intervals !== captionIntervals) {
                captionIntervals = intervals
                selected?.let { inputNow.providerCueTiming(it, intervals) }
            }
            val selection = if (audio != null && candidate != null && proof != null && provider.canonicalVtt != null)
                GatewayCaptionSelection(candidate.id, provider.canonicalVtt, "${audio.ordinal}:${audio.language.orEmpty()}")
            else null
            gatewayNow.select(selection, audioAvailable = audio != null)
        }
        inputNow.offsets.supports(audio = false, subtitles = options.subtitles.any { it.selected })
        latestObserve(PlayerFact.Tracks(options))
    }

    fun retime() {
        val inputNow = latestInput
        renderBrowserSubtitleTiming(inputNow.subtitleSync, video, activeProvider()?.element, inputNow.timelineOffsetMillis)
        liftCues(video, browserCueLine(look, cover.covered))
    }

    fun providerElement(id: String): HTMLTrackElement? =
        runCatching { latestInput.providerTrackId(id) }.getOrNull()?.let { tracks[it]?.element }

    fun matchesSubtitle(track: PlaybackTrack, subtitle: AirPlaySubtitle): Boolean {
        val language = subtitle.language?.lowercase()
        val name = subtitle.name?.trim()
        return (language != null && track.language?.lowercase() == language) ||
            (name != null && listOfNotNull(track.name, track.label).any { it.trim() == name })
    }

    fun applySubtitleChoice(subtitle: AirPlaySubtitle): Boolean {
        val hls = hlsController
        if (hls != null) return when (subtitle.mode) {
            AirPlaySubtitleMode.Provider -> {
                val id = subtitle.providerId ?: selected
                val element = id?.let(::providerElement)
                if (element == null) false else {
                    if (!selectBrowserSubtitle(video, element, -1, hls)) return false
                    selected = id
                    embeddedTracks = readBrowserEmbeddedTracks(video)
                    true
                }
            }
            AirPlaySubtitleMode.Playlist -> {
                val match = embeddedTracks.firstOrNull { matchesSubtitle(it, subtitle) } ?: embeddedTracks.firstOrNull()
                if (match == null) false else {
                    if (!selectBrowserSubtitle(video, null, match.id, hls)) return false
                    selected = null
                    embeddedTracks = readBrowserEmbeddedTracks(video)
                    true
                }
            }
            AirPlaySubtitleMode.Off -> {
                if (!selectBrowserSubtitle(video, null, -1, hls)) return false
                selected = null
                embeddedTracks = readBrowserEmbeddedTracks(video)
                true
            }
        }
        selectAirPlaySubtitle(video, subtitle.mode.name, subtitle.language.orEmpty(), subtitle.name.orEmpty(), subtitle.providerId.orEmpty())
        embeddedTracks = readBrowserEmbeddedTracks(video)
        return true
    }

    fun applyNativeSubtitle(subtitle: AirPlaySubtitle): Boolean {
        selectAirPlaySubtitle(video, subtitle.mode.name, subtitle.language.orEmpty(), subtitle.name.orEmpty(), subtitle.providerId.orEmpty())
        embeddedTracks = readBrowserEmbeddedTracks(video)
        return when (subtitle.mode) {
            AirPlaySubtitleMode.Playlist -> embeddedTracks.any { it.selected }
            else -> true
        }
    }

    fun applyNativeAudio(audio: AirPlayAudio) {
        val current = readNativeAudioTracks(video)
        if (current.isNotEmpty()) {
            val index = chooseNativeAudioTrack(current.map { NativeAudioTrack(it.id, it.language, it.name ?: it.label, it.selected) }, audio)
            if (index != null) selectNativeAudioTrack(video, index)
        }
        refreshAudio(null)
    }

    fun refreshTextTracks() {
        embeddedTracks = readBrowserEmbeddedTracks(video)
        val pending = pendingHlsSubtitle
        if (pending != null && hlsController != null && applySubtitleChoice(pending)) pendingHlsSubtitle = null
        if (hlsController == null) {
            val native = nativeSubtitlePending
            if (native != null) {
                nativeSubtitlePending = null
                if (!applyNativeSubtitle(native)) nativeSubtitlePending = native
            }
        }
        retime()
    }

    fun reportWork(ranges: List<BufferedRange>) = latestObserve(bufferedWork(ranges, (video.currentTime * 1000).toLong()))

    fun reportBuffered() {
        if (!playLifetime.active) return
        val ranges = browserBufferedRanges(video)
        if (ranges != reportedBuffered) {
            reportedBuffered = ranges
            latestObserve(latestInput.mediaBuffered(ranges))
            reportWork(ranges)
        }
    }

    fun reportProgress() {
        val inputNow = latestInput
        val position = (video.currentTime * 1000).toLong()
        val duration = video.duration.takeIf { it.isFinite() }?.let { (it * 1000).toLong() }
        val fact = airPlay.progress(inputNow, position, duration, video.readyState.toInt(), video.seeking, video.paused) ?: return
        progressMark.titleMillis = fact.positionMillis
        latestObserve(fact)
    }

    fun present() {
        if (!playLifetime.active) return
        reportProgress()
        reportBuffered()
        latestObserve(PlayerFact.Presentation(PresentationProof.BrowserCompositorPresented))
    }

    fun reportFailure() {
        latestGatewayTiming?.select(null)
        retainedAudio = false
        latestObserve(PlayerFact.Failed)
    }

    fun applyPlaybackPaused(shouldPause: Boolean) {
        if (nativeStartPending) {
            if (shouldPause) video.pause()
            return
        }
        val request = ++playLifetime.playRequest
        if (shouldPause) video.pause()
        else requestBrowserPlay(video,
            { if (playLifetime.active && playLifetime.playRequest == request) latestObserve(PlayerFact.Status("Paused")) },
            { if (playLifetime.active && playLifetime.playRequest == request) latestObserve(PlayerFact.Failed) })
    }

    fun destroySource() {
        destroyHls()
        tracks.values.forEach { it.element.remove() }
        tracks.clear()
    }

    var onHlsFatal: () -> Unit = {}

    fun loadHls(target: PlaybackInput, carry: AirPlayCarry, startTitleMillis: Long?, restore: Boolean) {
        destroyHls()
        if (video.getAttribute("src") != null) {
            video.pause()
            video.removeAttribute("src")
            video.load()
        }
        video.volume = carry.volume.coerceIn(0f, 1f).toDouble()
        video.muted = carry.muted
        video.playAtSpeed(carry.speed)
        nativeStartPending = false
        nativeApplied = false
        pendingNativeStart = null
        nativeSubtitlePending = null
        if (!restore) pendingHlsSubtitle = null
        val startSeconds = when {
            target.live -> -1.0
            startTitleMillis != null -> target.mediaSeekPosition(startTitleMillis).coerceAtLeast(0) / 1000.0
            else -> target.positionMillis.coerceAtLeast(0) / 1000.0
        }
        val audioPreference = if (restore) carry.audio.language.orEmpty() else target.preferences.preferred_audio_language.orEmpty()
        val subtitlePreference = when {
            restore -> if (carry.subtitle.mode == AirPlaySubtitleMode.Playlist) carry.subtitle.language.orEmpty() else ""
            target.preferences.subtitleMode != "never" -> target.preferences.preferred_subtitle_language.orEmpty()
            else -> ""
        }
        val controller = Hls(hlsPreferences(audioPreference, subtitlePreference, startSeconds))
        var restoreAudio = restore
        val event = Hls.Events.ERROR
        val listener = listenForFatalHlsError(controller, event) {
            if (hlsController === controller) onHlsFatal()
        }
        hlsHandles.removeErrors = { removeHlsErrorListener(controller, event, listener) }
        controller.subtitleDisplay = if (restore) carry.subtitle.mode == AirPlaySubtitleMode.Playlist
            else subtitleModeEnabled(latestAutomatic.subtitleMode, target.preferences.preferred_audio_language, null)
        val audioUpdated = Hls.Events.AUDIO_TRACKS_UPDATED
        val audioSwitched = Hls.Events.AUDIO_TRACK_SWITCHED
        val audioUpdatedListener = listenForHlsEvent(controller, audioUpdated) {
            if (!playLifetime.active || hlsController !== controller) return@listenForHlsEvent
            refreshAudio(controller)
            if (restoreAudio) {
                val wanted = carry.audio
                val current = readHlsAudioTracks(controller)
                val index = chooseNativeAudioTrack(current.map { NativeAudioTrack(it.id, it.language, it.name ?: it.label, it.selected) }, wanted)
                if (index != null && current.firstOrNull { it.selected }?.id != index) {
                    selectHlsAudioTrack(controller, index)
                    refreshAudio(controller)
                }
                restoreAudio = false
            }
            val pending = pendingHlsSubtitle
            if (pending != null && applySubtitleChoice(pending)) pendingHlsSubtitle = null
        }
        val audioSwitchedListener = listenForHlsEvent(controller, audioSwitched) {
            if (!playLifetime.active || hlsController !== controller) return@listenForHlsEvent
            refreshAudio(controller)
            audioSwitching = false
        }
        val audioSwitchingEvent = Hls.Events.AUDIO_TRACK_SWITCHING
        val switchingListener = listenForHlsEvent(controller, audioSwitchingEvent) {
            if (!playLifetime.active || hlsController !== controller) return@listenForHlsEvent
            audioSwitching = true
            latestGatewayTiming?.select(null)
        }
        val levelLoaded = Hls.Events.LEVEL_LOADED
        val levelListener = if (gateway != null) listenForRetainedHlsAudio(controller, levelLoaded) {
            if (playLifetime.active && hlsController === controller) {
                retainedAudio = it
                if (!it) latestGatewayTiming?.select(null)
            }
        } else null
        val buffersCreated = Hls.Events.BUFFER_CREATED
        val soundOnlyListener = listenForSoundOnlyStart(controller, buffersCreated, video) {
            if (playLifetime.active && hlsController === controller) present()
        }
        hlsHandles.removeAudio = {
            removeHlsListener(controller, buffersCreated, soundOnlyListener)
            removeHlsListener(controller, audioUpdated, audioUpdatedListener)
            removeHlsListener(controller, audioSwitched, audioSwitchedListener)
            removeHlsListener(controller, audioSwitchingEvent, switchingListener)
            levelListener?.let { removeHlsListener(controller, levelLoaded, it) }
        }
        hlsController = controller
        refreshAudio(controller)
        controller.loadSource(target.uri)
        controller.attachMedia(video)
        applyPlaybackPaused(carry.paused)
    }

    fun loadNative(target: PlaybackInput, carry: AirPlayCarry, startTitleMillis: Long? = carry.placeMillis) {
        destroyHls()
        video.pause()
        video.volume = carry.volume.coerceIn(0f, 1f).toDouble()
        video.muted = carry.muted
        video.playAtSpeed(carry.speed)
        nativeCarry = carry
        nativeStartPending = true
        nativeApplied = false
        pendingNativeStart = startTitleMillis ?: (target.positionMillis + target.timelineOffsetMillis)
        pendingHlsSubtitle = null
        nativeSubtitlePending = carry.subtitle
        video.src = target.uri
    }

    fun applyAirPlayAction(action: AirPlayAction) {
        when (action) {
            is AirPlayAction.SwapToNative -> {
                nativeCarry = action.carry
                loadNative(action.input, action.carry)
            }
            is AirPlayAction.LoadNativeInput -> {
                nativeCarry = action.carry
                loadNative(action.input, action.carry)
            }
            is AirPlayAction.ReturnToHls -> {
                nativeCarry = action.carry
                pendingHlsSubtitle = action.carry.subtitle
                loadHls(action.input, action.carry, action.carry.placeMillis, restore = true)
                if (action.notice && airPlayUi?.owner === video) airPlayUi.showNotice(AIRPLAY_NOTICE_TEXT)
            }
        }
    }

    fun handleVideoError() {
        val inputNow = latestInput
        if (airPlay.phase == BrowserAirPlayPhase.ReturningHls) return
        if (airPlay.active && airPlay.engine == BrowserPlaybackEngine.Native) {
            val place = airPlay.placeToReopen()
            if (airPlay.phase == BrowserAirPlayPhase.NativeAirPlay && inputNow.remoteSeek != null &&
                reopenedInputId != inputNow.id && place != null) {
                reopenedInputId = inputNow.id
                airPlay.reopeningNative(inputNow, currentCarry())
                latestObserve(PlayerFact.Status("Buffering"))
                inputNow.remoteSeek.invoke(place)
                return
            }
            val action = airPlay.nativeError(inputNow, currentCarry())
            if (action != null) {
                elementLifetime.deactivate(inputNow.id)
                if (airPlayUi?.owner === video) airPlayUi.active = false
                if (browserAirPlayIsWireless(video)) {
                    targetDisabledForReturn = true
                    browserAirPlayDisable(video, true)
                }
                applyAirPlayAction(action)
                return
            }
        }
        reportFailure()
    }
    onHlsFatal = { handleVideoError() }

    LaunchedEffect(video, fill) { video.style.objectFit = if (fill) "cover" else "contain" }
    LaunchedEffect(captionStyle, look) {
        captionStyle.textContent = "#$captionId::cue {${browserCaptionDeclarations(look)}}"
        latestObserve(PlayerFact.Properties(video.volume.toFloat(), video.playbackRate, look.scale))
    }
    LaunchedEffect(video) { snapshotFlow { browserCueLine(look, cover.covered) }.collect { liftCues(video, it) } }
    LaunchedEffect(video, input, candidates, audioTracks, embeddedTracks, retainedAudio, audioSwitching) { publishTracks() }
    LaunchedEffect(input, video) { input.monitorTimingRequests(this); input.subtitleSync.requests.collectLatest { retime() } }
    LaunchedEffect(gatewayTiming) {
        if (gatewayTiming != null) input.subtitleSync.ui.map { it.availability }.distinctUntilChanged().collectLatest {
            if (it == SubtitleSyncAvailability.Accepted) retime()
        }
    }
    DisposableEffect(gatewayTiming) { onDispose { gatewayTiming?.select(null) } }

    DisposableEffect(video) {
        val container = requireNotNull(document.getElementById("viptv-video-layer") as? HTMLElement)
        video.id = captionId
        container.appendChild(video)
        container.appendChild(captionStyle)
        BrowserPictureInPictureVideo.attach(video)
        playLifetime.active = true
        val listeners = DomListeners()
        var disposed = false
        observeBrowserFrame(video) { present() }
        listeners.on(video.textTracks, "addtrack") { if (!disposed) refreshTextTracks() }
        listeners.on(video.textTracks, "removetrack") { if (!disposed) refreshTextTracks() }
        listeners.on(video.textTracks, "change") { if (!disposed) refreshTextTracks() }
        listeners.on(video, "seeking") { latestInput.subtitleSync.discontinuity() }
        listeners.on(video, "seeked") {
            if (disposed) return@on
            if (hlsController == null && !nativeStartPending && !nativeApplied) {
                nativeCarry?.let { carry ->
                    applyNativeSubtitle(carry.subtitle)
                    applyNativeAudio(carry.audio)
                    nativeApplied = true
                }
            }
            reportProgress()
        }
        listeners.on(video, "loadedmetadata") {
            if (disposed) return@on
            val inputNow = latestInput
            airPlay.metadata(inputNow)
            val startTitle = pendingNativeStart
            if (!inputNow.live) {
                val mediaStart = if (startTitle != null) inputNow.mediaSeekPosition(startTitle) else inputNow.positionMillis
                video.currentTime = mediaStart.coerceAtLeast(0) / 1000.0
            }
            pendingNativeStart = null
            if (hlsController == null) {
                val carry = nativeCarry
                if (nativeStartPending) {
                    nativeStartPending = false
                    if (carry != null) {
                        if (applyNativeSubtitle(carry.subtitle)) nativeSubtitlePending = null
                        refreshAudio(null)
                        applyNativeAudio(carry.audio)
                        nativeApplied = true
                    }
                    refreshTextTracks()
                    applyPlaybackPaused(latestPaused)
                } else if (!nativeApplied) {
                    applyNativeSubtitle(currentSubtitle())
                    refreshAudio(null)
                    applyNativeAudio(currentAudio())
                    nativeApplied = true
                    refreshTextTracks()
                    applyPlaybackPaused(latestPaused)
                }
            } else {
                if (targetDisabledForReturn) {
                    targetDisabledForReturn = false
                    browserAirPlayDisable(video, false)
                }
                if (!subtitleTouched) hlsController?.subtitleDisplay =
                    subtitleModeEnabled(latestAutomatic.subtitleMode, inputNow.preferences.preferred_audio_language, audioLanguage)
                refreshTextTracks()
                reportProgress()
            }
            reportBuffered()
        }
        listeners.on(video, "progress") { if (!disposed) reportBuffered() }
        listeners.on(video, "play") { if (!disposed) latestObserve(PlayerFact.Status("Playing")) }
        listeners.on(video, "pause") { if (!disposed) latestObserve(PlayerFact.Status("Paused")) }
        listeners.on(video, "playing") {
            if (disposed) return@on
            if (hlsController == null && !nativeStartPending && !nativeApplied) {
                nativeCarry?.let { carry ->
                    applyNativeSubtitle(carry.subtitle)
                    applyNativeAudio(carry.audio)
                    nativeApplied = true
                }
            }
        }
        listeners.on(video, "waiting") {
            if (disposed) return@on
            latestObserve(PlayerFact.Status("Buffering"))
            reportWork(browserBufferedRanges(video))
        }
        listeners.on(video, "canplay") {
            if (disposed) return@on
            latestObserve(PlayerFact.Status(if (video.paused) "Paused" else "Playing"))
            if (hlsController == null && !nativeStartPending && !nativeApplied) {
                nativeCarry?.let { carry ->
                    applyNativeSubtitle(carry.subtitle)
                    applyNativeAudio(carry.audio)
                    nativeApplied = true
                }
            }
        }
        listeners.on(video, "timeupdate") {
            if (disposed) return@on
            reportProgress()
            val timing = latestInput.subtitleSync.ui.value
            if (!video.paused && (timing.automatic || timing.manual || timing.applying)) retime()
        }
        listeners.on(video, "error") { if (!disposed) handleVideoError() }
        listeners.on(video, "ended") { if (!disposed) latestObserve(PlayerFact.Status("Ended")) }

        val supported = browserAirPlaySupported(video)
        airPlay.setSupported(supported)
        if (airPlayUi != null && (airPlayUi.owner == null || airPlayUi.owner === video)) {
            airPlayUi.owner = video
            airPlayUi.available = false
            airPlayUi.active = false
            airPlayUi.choose = if (supported) ({ browserAirPlayShowPicker(video) }) else null
        }
        if (supported) {
            listeners.on(video, "webkitplaybacktargetavailabilitychanged") { event ->
                if (disposed) return@on
                val available = browserAirPlayAvailability(event)
                airPlay.setAvailable(available)
                if (airPlayUi?.owner === video) airPlayUi.available = available
            }
            listeners.on(video, "webkitcurrentplaybacktargetiswirelesschanged") {
                if (disposed) return@on
                val inputNow = latestInput
                val wireless = browserAirPlayIsWireless(video)
                val action = airPlay.wirelessChanged(wireless, inputNow, currentCarry(), video.paused)
                if (wireless) elementLifetime.activate(latestVideoKey) else elementLifetime.deactivate(inputNow.id)
                if (airPlayUi?.owner === video) airPlayUi.active = wireless
                if (action != null) applyAirPlayAction(action)
            }
        }
        onDispose {
            disposed = true
            listeners.clear()
            playLifetime.active = false
            playLifetime.playRequest++
            if (airPlayUi?.owner === video) {
                airPlayUi.owner = null
                airPlayUi.available = false
                airPlayUi.active = false
                airPlayUi.choose = null
            }
            BrowserPictureInPictureVideo.detach(video) {
                destroySource()
                if (video.parentNode === container) container.removeChild(video)
                if (captionStyle.parentNode === container) container.removeChild(captionStyle)
            }
        }
    }

    LaunchedEffect(video, input) {
        val sourceInput = input
        val carryBefore = if (airPlay.active) currentCarry() else null
        val activeAction = airPlay.inputChanged(sourceInput, latestPaused, carryBefore ?: AirPlayCarry(
            placeMillis = if (sourceInput.live) null else sourceInput.positionMillis + sourceInput.timelineOffsetMillis,
            paused = latestPaused, speed = sourceInput.chosenSpeed, volume = sourceInput.initialVolume.coerceIn(0f, 1f),
            muted = video.muted, audio = AirPlayAudio(sourceInput.selectedAudioLanguage), subtitle = AirPlaySubtitle()))
        tracks.values.forEach { it.element.remove() }
        tracks.clear()
        selected = null
        subtitleTouched = false
        requestedSubtitle = null
        requestedRestore = null
        requestedEmbedded = null
        embeddedTracks = emptyList()
        audioTracks = emptyList()
        audioLanguage = null
        captionIntervals = emptyList()
        retainedAudio = false
        audioSwitching = false
        subtitleRequest = 0L
        reportedBuffered = null
        pendingNativeStart = null
        nativeCarry = null
        nativeStartPending = false
        nativeApplied = false
        reopenedInputId = null
        pendingHlsSubtitle = null
        nativeSubtitlePending = null
        destroyHls()
        progressMark.titleMillis = sourceInput.positionMillis + sourceInput.timelineOffsetMillis
        if (activeAction is AirPlayAction.LoadNativeInput) {
            loadNative(activeAction.input, activeAction.carry)
        } else {
            val playlist = sourceInput.isHlsPlaylist()
            val useHls = playlist && Hls.isSupported()
            val start = if (sourceInput.live) null else sourceInput.positionMillis + sourceInput.timelineOffsetMillis
            airPlay.sourceLoaded(sourceInput, if (useHls) BrowserPlaybackEngine.Hls else BrowserPlaybackEngine.Native, start, latestPaused)
            val carry = AirPlayCarry(placeMillis = start, paused = latestPaused, speed = sourceInput.chosenSpeed,
                volume = sourceInput.initialVolume.coerceIn(0f, 1f), muted = video.muted,
                audio = AirPlayAudio(sourceInput.selectedAudioLanguage), subtitle = AirPlaySubtitle())
            if (useHls) loadHls(sourceInput, carry, startTitleMillis = null, restore = false)
            else loadNative(sourceInput, carry, startTitleMillis = start)
        }
    }

    LaunchedEffect(hlsController, input, audioLanguage, automatic) {
        val hls = hlsController ?: return@LaunchedEffect
        if (!subtitleTouched) hls.subtitleDisplay = subtitleModeEnabled(automatic.subtitleMode, automatic.preferred_audio_language, audioLanguage)
    }
    LaunchedEffect(video, input, candidates, audioLanguage, automatic, subtitleTouched, requestedSubtitle, requestedEmbedded, subtitleRequest) {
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
            nativeSubtitlePending = null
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
                val inputNow = latestInput
                when (command) {
                    is PlayerCommand.Seek -> {
                        val end = browserSeekableEndMillis(video).toLong().takeIf { it >= 0 }
                        when (airPlay.seekDecision(inputNow, command.positionMillis, end)) {
                            AirPlaySeek.Native -> video.currentTime = inputNow.mediaSeekPosition(command.positionMillis).coerceAtLeast(0) / 1000.0
                            AirPlaySeek.Reopen -> inputNow.remoteSeek?.invoke(command.positionMillis)
                            AirPlaySeek.Ordinary -> if (inputNow.remoteSeek != null) inputNow.remoteSeek.invoke(command.positionMillis)
                                else video.currentTime = command.positionMillis.coerceAtLeast(0) / 1000.0
                        }
                    }
                    is PlayerCommand.Volume -> video.volume = command.value.coerceIn(0f, 1f).toDouble()
                    is PlayerCommand.SelectTrack -> when (command.kind) {
                        PlaybackTrackKind.Subtitle -> {
                            requestedSubtitle = command.id?.takeIf { it < 0 }?.let { requireNotNull(inputNow.providerSubtitle(it)) }
                            requestedEmbedded = command.id?.takeIf { it >= 0 }
                            requestedRestore = command.providerRestore
                            subtitleTouched = true
                            subtitleRequest++
                        }
                        PlaybackTrackKind.Audio -> if (command.id != null) {
                            val hls = hlsController
                            if (hls != null) selectHlsAudioTrack(hls, command.id)
                            else selectNativeAudioTrack(video, command.id)
                            refreshAudio(hls)
                        }
                    }
                    is PlayerCommand.Speed -> video.playAtSpeed(command.value)
                }
                latestObserve(PlayerFact.Properties(video.volume.toFloat(), video.playbackRate, look.scale))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { latestInput.controlFailed(command.control, error.controlCause(), command.failureObserver(latestObserve)) }
        }
    }
    LaunchedEffect(paused, video, input.id) {
        applyPlaybackPaused(paused)
    }
}
