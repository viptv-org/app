package org.viptv.app.player

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import org.jetbrains.skia.Rect
import org.viptv.app.connection.subtitleMode
import org.viptv.app.player.mpv.*
import org.viptv.engine.wire.SubtitleCandidate
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private const val SOURCE_CUT = "source_cut"

@Composable
internal fun MpvPlayerSurface(input: PlaybackInput, paused: Boolean, fill: Boolean, modifier: Modifier, observe: (PlayerFact) -> Unit, commands: Flow<PlayerCommand>) {
    key(input) {
        val host = mpvHost()
        val result = remember { runCatching { host.session(input) } }
        val session = result.getOrNull()
        val latestObserve by rememberUpdatedState(observe)
        val latestPaused by rememberUpdatedState(paused)
        if (session == null) {
            LaunchedEffect(Unit) { reportNativePlaybackFailure("mpv_initialization_failed"); latestObserve(PlayerFact.Failed) }
        } else {
        var revision by remember { mutableLongStateOf(0) }
        val renderer = remember { MpvRenderer(session, host) { revision++ } }
        val presented = remember { AtomicBoolean(false) }
        val lastDrawn = remember { AtomicLong(0) }
        val lastDropped = remember { AtomicLong(0) }
        val scope = rememberCoroutineScope()
        var opened by remember { mutableStateOf(false) }
        var subtitleTouched by remember { mutableStateOf(false) }
        var subtitleJob by remember { mutableStateOf<Job?>(null) }
        val providerIds = remember { mutableStateMapOf<String, Int>() }
        val subtitleDirectory = subtitleCacheDirectory()
        val subtitleFiles = remember { mutableListOf<File>() }
        val requiredAudio = remember { RequiredAudioSelection(input.requiredAudioIndex) }
        val transport = remember { PlaybackTransportGate() }
        val slateDetector = remember { ErrorSlateDetector(input.durationMillis) }
        val slateWarm = remember { AtomicBoolean(false) }
        val candidates by input.providerSubtitles.collectAsState()
        val state by session.state.collectAsState()
        DisposableEffect(renderer) {
            renderer.start()
            onDispose {
                input.stats.stalled(false)
                renderer.close()
                subtitleFiles.forEach { it.delete() }
            }
        }
        fun present(positionMillis: Long, atNanos: Long) {
            if (presented.compareAndSet(false, true)) scope.launch {
                latestObserve(input.mediaProgress(positionMillis, session.state.value.durationMs))
                latestObserve(PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted, atNanos, exact = false))
            }
        }
        fun undecodable(source: MpvState) = (source.picture == MpvPicture.Undecodable).also { if (it) latestObserve(PlayerFact.Undecodable) }
        val cover = rememberCaptionCover()
        val look by rememberUpdatedState(LocalCaptionLook.current ?: captionLook(input.preferences))
        Canvas(modifier.then(cover.modifier).onSizeChanged { renderer.desiredWidth = it.width; renderer.desiredHeight = it.height; host.redraw() }) {
            revision // A native update invalidates this draw, independently of progress polling.
            drawIntoCanvas { target ->
                renderer.image?.let { image ->
                    target.nativeCanvas.drawImageRect(image, Rect.makeWH(size.width, size.height))
                    val frame = renderer.generation
                    if (frame > 0 && lastDrawn.getAndSet(frame) != frame) {
                        val now = System.nanoTime()
                        org.viptv.app.DesktopTorrentFrames.presented(renderer.framePositionMs, now)
                        renderer.drawn()
                        present(renderer.framePositionMs, now)
                    }
                }
            }
            // The first scaled sample costs a one-time Skia setup; spend it on the opening frame, not at 2 s.
            if (!slateWarm.get() && renderer.generation > 0 && slateWarm.compareAndSet(false, true)) renderer.graySample()
            val position = renderer.framePositionMs
            if (state.status == "Playing" && slateDetector.due(position, state.durationMs)) renderer.graySample()?.let { sample ->
                val value = session.state.value
                if (slateDetector.take(position, value.durationMs, sample, slateLowBitrate(value.bitrate, value.width, value.height))) {
                    input.diagnostics?.invoke("error_slate=probable position_ms=$position bitrate=${value.bitrate} size=${value.width}x${value.height}")
                    scope.launch { latestObserve(PlayerFact.ProbableErrorSlate) }
                }
            }
        }
        LaunchedEffect(session) {
            try {
                session.open(input)
                if (undecodable(session.state.value)) return@LaunchedEffect
                when (val choice = requiredAudio.choose(session.state.value.audio.map { AudioCandidate(it.id) }, tracksKnown = true)) {
                    is RequiredAudioChoice.Select -> {
                        session.property("aid", choice.id.toString())
                        check(session.selectedAudio() == choice.id)
                    }
                    RequiredAudioChoice.Unavailable -> error("Required audio unavailable")
                    RequiredAudioChoice.Unchanged -> Unit
                }
                opened = true
                transport.request(latestPaused, session.state.value.status)
                session.toneMapHdrSource()
                session.property("pause", if (latestPaused) "yes" else "no")
                // mpv names a width as soon as it has the header and draws black until it has decoded up to the place.
                val start = session.state.first { it.atPlace }
                if (undecodable(start)) return@LaunchedEffect
                renderer.authorizePresentation()
                if (start.picture == MpvPicture.None) present(start.positionMs, System.nanoTime())
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { reportNativePlaybackFailure(playbackFailureSummary(input, "mpv_open_failed", error.message ?: "Media could not be opened")); latestObserve(PlayerFact.Failed) }
        }
        LaunchedEffect(paused) {
            if (!opened) return@LaunchedEffect
            try {
                transport.request(paused, state.status)
                session.property("pause", if (paused) "yes" else "no")
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { input.controlFailed(PlaybackControl.PlayPause, error.controlCause(), latestObserve) }
        }
        LaunchedEffect(session) { input.offsets.supports(audio = true, subtitles = true) }
        LaunchedEffect(opened, session) {
            if (!opened) return@LaunchedEffect
            input.offsets.audioRequests.collect { request ->
                try {
                    session.property("audio-delay", (request.timing / 1_000_000.0).toString())
                    input.offsets.audioRendered(request)
                } catch (error: CancellationException) { throw error }
                catch (_: Exception) { input.offsets.audioRefused(request) }
            }
        }
        LaunchedEffect(opened, session) {
            if (!opened) return@LaunchedEffect
            var first = true
            input.subtitleSync.requests.collectLatest { request ->
                try {
                    val offset = request.timing.manualUs ?: 0L
                    val repaint = !first || offset != 0L
                    first = false
                    if (repaint) renderer.subtitleDelay(offset) else session.subtitleDelay(offset)
                    input.subtitleSync.rendered(request, input.mediaProgress(session.state.value.positionMs, null).positionMillis * 1000)
                } catch (error: CancellationException) { throw error }
                catch (_: Exception) { input.subtitleSync.refused(request) }
            }
        }
        LaunchedEffect(opened, session) {
            if (!opened) return@LaunchedEffect
            var applied = mpvCaptionOptions(captionLook(input.preferences))
            snapshotFlow { mpvCaptionOptions(look, cover.covered) }.collect { options ->
                val changed = options.filter { (name, value) -> applied[name] != value }
                applied = options
                for ((name, value) in changed) try { session.property(name, value) }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { input.controlFailed(PlaybackControl.SubtitleStyle, error.controlCause(), latestObserve) }
            }
        }
        var fillSettled by remember { mutableStateOf(false) }
        LaunchedEffect(opened, fill) {
            if (!opened) return@LaunchedEffect
            try {
                session.property("panscan", if (fill) "1.0" else "0.0")
                fillSettled = true
            } catch (error: CancellationException) { throw error }
            // The panscan at open is the default, not a viewer command: only a later change is theirs to see.
            catch (error: Exception) { input.controlFailed(PlaybackControl.Fill, error.controlCause(), if (fillSettled) latestObserve else null) }
        }
        suspend fun attach(candidate: SubtitleCandidate, restore: Long? = null): Int {
            providerIds[candidate.id]?.let { return it }
            val original = withTimeoutOrNull(8_000) { input.loadProviderSubtitle(candidate.id, restore) } ?: error("Subtitle load timed out")
            val content = shiftSubtitleBytes(original, input.timelineOffsetMillis)
            var temporary: File? = null
            val file = try {
                withContext(Dispatchers.IO) {
                    val header = content.take(128).toByteArray().decodeToString().trimStart('\uFEFF', ' ', '\r', '\n')
                    val suffix = when { header.startsWith("WEBVTT") -> ".vtt"; header.startsWith("[Script Info]") -> ".ass"; else -> ".srt" }
                    File.createTempFile("viptv-subtitle-", suffix, subtitleDirectory).also { temporary = it; it.writeBytes(content) }
                }
            } catch (error: Throwable) {
                withContext(NonCancellable + Dispatchers.IO) { temporary?.delete() }
                throw error
            }
            // mpv may read asynchronously after sub-add: retain until this session closes.
            subtitleFiles.add(file)
            currentCoroutineContext().ensureActive()
            val digest = withContext(Dispatchers.Default) { MessageDigest.getInstance("SHA-256").digest(original).toHexString() }
            val before = session.state.value.subtitles.map { it.id }.toSet()
            session.command("sub-add", file.absolutePath, "cached", candidate.label, candidate.language ?: "")
            val id = withTimeoutOrNull(5_000) {
                while (true) {
                    session.state.value.subtitles.firstOrNull { it.id !in before }?.let { return@withTimeoutOrNull it.id }
                    delay(25)
                }
                @Suppress("UNREACHABLE_CODE") 0
            } ?: error("Subtitle renderer could not open the track")
            input.identifyProviderTiming(candidate.id, digest)
            providerIds[candidate.id] = id
            return id
        }
        fun selectSubtitle(candidate: SubtitleCandidate?, id: Int?, chosen: Boolean = false, restore: Long? = null) {
            val previous = subtitleJob
            previous?.cancel()
            subtitleJob = scope.launch {
                try {
                    previous?.join(); ensureActive()
                    if (!input.permitsProviderRestore(restore, candidate?.id)) return@launch
                    val target = candidate?.let { attach(it, restore) } ?: id
                    ensureActive()
                    if (!input.permitsProviderRestore(restore, candidate?.id)) return@launch
                    if (chosen && candidate == null && target != null && !input.live && latestPaused) {
                        renderer.selectPausedSubtitle(target)
                    } else session.property("sid", target?.toString() ?: "no")
                } catch (error: CancellationException) { throw error }
                catch (error: Exception) { input.controlFailed(PlaybackControl.Track, error.controlCause(), if (chosen) latestObserve else null) }
            }
        }
        LaunchedEffect(commands, session) {
            commands.collect { command ->
                val remoteSeek = input.remoteSeek
                if (command is PlayerCommand.Seek && remoteSeek != null) { slateDetector.reset(); remoteSeek(command.positionMillis) }
                else if (opened) try {
                    when (command) {
                        is PlayerCommand.Seek -> {
                            slateDetector.reset()
                            input.subtitleSync.discontinuity()
                            input.diagnostics?.invoke("seek_requested target_ms=${command.positionMillis} opened=$opened")
                            session.command("seek", (command.positionMillis.coerceAtLeast(0) / 1000.0).toString(), "absolute+exact")
                        }
                        is PlayerCommand.Volume -> session.property("volume", (command.value.coerceIn(0f, 1f) * 100).toString())
                        is PlayerCommand.Speed -> session.property("speed", command.value.coerceIn(.25, 2.0).toString())
                        is PlayerCommand.SelectTrack -> if (command.kind == PlaybackTrackKind.Audio) {
                            requiredAudio.userSelected()
                            session.property("aid", command.id?.toString() ?: "no")
                        } else {
                            subtitleTouched = true
                            val provider = command.id?.takeIf { it < 0 }?.let { requireNotNull(input.providerSubtitle(it)) }
                            selectSubtitle(provider, command.id?.takeIf { it >= 0 }, chosen = true, restore = command.providerRestore)
                        }
                    }
                } catch (error: CancellationException) { throw error }
                catch (error: Exception) { input.controlFailed(command.control, error.controlCause(), command.failureObserver(latestObserve)) }
            }
        }
        val embeddedSubtitles = state.subtitles.filterNot { it.id in providerIds.values }
        val embeddedSubtitleKey = embeddedSubtitles.map { listOf(it.id, it.language, it.name, it.forced, it.default) }
        val automatic by input.automaticSubtitles.collectAsState()
        LaunchedEffect(candidates, opened, subtitleTouched, state.audio, embeddedSubtitleKey, automatic) {
            if (!opened || subtitleTouched) return@LaunchedEffect
            val selected = state.subtitles.firstOrNull { it.selected }
            when (val decision = desktopAutoSubtitleDecision(
                preferences = automatic,
                audio = state.audio,
                embeddedSubtitles = embeddedSubtitles,
                selectedSubtitle = selected,
                providerCandidates = candidates,
            )) {
                DesktopAutoSubtitle.Keep -> Unit
                DesktopAutoSubtitle.Off -> selectSubtitle(null, null)
                DesktopAutoSubtitle.Auto -> session.property("sid", "auto")
                is DesktopAutoSubtitle.Embedded -> selectSubtitle(null, decision.id)
                is DesktopAutoSubtitle.Provider -> selectSubtitle(decision.candidate, null)
            }
        }
        val selectedProvider = providerIds.entries.firstOrNull { (_, id) -> state.subtitles.any { it.id == id && it.selected } }?.key
        LaunchedEffect(state.error) {
            if (state.error == MPV_SOURCE_CUT) reportNativePlaybackFailure(playbackFailureSummary(input, SOURCE_CUT, "The source stopped before its end"))
        }
        LaunchedEffect(state, candidates, embeddedSubtitles, selectedProvider) {
            if (opened) state.readToMs?.let(input::mediaRead)
            if (opened) latestObserve(input.mediaProgress(state.positionMs, state.durationMs))
            if (state.error == MPV_SOURCE_CUT) input.failureDetail = PlaybackErrorDetail(SOURCE_CUT)
            if (state.error != null) latestObserve(PlayerFact.Failed)
            else if (opened && transport.accept(state.status)) latestObserve(PlayerFact.Status(state.status))
            if (opened) state.work()?.let(latestObserve)
            if (opened) state.startupFill?.let { latestObserve(PlayerFact.Startup(it)) }
            if (opened) state.reportStats(input.stats, presented.get(), lastDropped)
            latestObserve(PlayerFact.Properties(state.volume, state.speed, state.subtitleScale))
            val tracks = PlaybackTracks(state.audio, embeddedSubtitles + input.providerTracks(selectedProvider))
            if (opened) input.reportTimingTracks(tracks)
            latestObserve(PlayerFact.Tracks(tracks))
        }
        LaunchedEffect(session) {
            while (true) {
                delay(2_000)
                val value = session.state.value
                input.diagnostics?.invoke("path=${renderer.path} gl=${renderer.glStatus} tone_map=${if (session.toneMapped) "on" else "off"} drawn=${lastDrawn.get()} source_fps=${value.sourceFps} dropped=${value.dropped} hw=${value.hwdec} buffering=${value.buffering} position_ms=${value.positionMs} video=${value.videoCodec} audio=${value.audioCodec} audio_output=${value.audioOutputChannels}")
            }
        }
        }
    }
}

private fun MpvState.reportStats(stats: PlaybackStats, presented: Boolean, lastDropped: AtomicLong) {
    stats.stalled(presented && buffering)
    stats.droppedFrames((dropped - lastDropped.getAndSet(dropped)).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
    cacheAheadMs?.let(stats::bufferedAhead)
    cacheBytesPerSecond?.let { stats.throughput(it * 8) }
    stats.sourceBitrate(bitrate)
    stats.decoders(if (loaded) hwdec.takeUnless { it == "no" } ?: "software" else null, audioCodec)
}
