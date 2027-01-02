package org.viptv.app.player

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.media3.common.*
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import org.viptv.app.connection.subtitleMode
import org.viptv.engine.wire.SubtitleCandidate

@UnstableApi
internal class AndroidPlaybackSession(context: Context, private val input: PlaybackInput,
    private val scope: CoroutineScope, var observe: (PlayerFact) -> Unit) {
    private fun emit(fact: PlayerFact) {
        if (fact == PlayerFact.Failed || fact == PlayerFact.Stuck || fact == PlayerFact.Undecodable) {
            reportTvAudio()
            reportPlace()
        }
        observe(fact)
    }

    // An error leaves the player idle, so no later tick reports the place.
    private fun reportPlace() {
        if (!closed && started && !cutShort) emit(place())
    }
    private fun place(positionMillis: Long = player.currentPosition) = input.mediaProgress(positionMillis,
        player.duration.takeIf { it != C.TIME_UNSET && it > 0 }, windowOffsetMillis())
    private val application = context.applicationContext
    private val tvPlaybackAttempt = input.tvPlaybackAttempt?.attachRenderer()?.also { input.tvPlaybackAttempt = it }
    private val subtitleCapture = AtomicReference<Media3PcmProbe?>()
    private val subtitleDelivery = MutableStateFlow(false)
    private var subtitleTimelineEligible = false
    private val cleanedSubtitles = Media3CleanedSubtitleParsers()
    private val libass = if (LibassAvailability.available) Media3Libass(cleanedSubtitles, input.diagnostics, input.stats) else null
    private val subtitleParsers = libass?.parsers ?: cleanedSubtitles
    @Volatile private var file: LocalFile? = null
    private var cutShort = false
    private var lookup: Job? = null
    private var lookupTarget: Long? = null
    private val loaded = LoadedBytes()
    private val pictures = ListedPictures()
    private val answers = LooperAnswers()
    private val avi = AviPlaces(startUs = audioClockStart(input.positionMillis) * 1_000)
    private val plainLive = input.live && Util.inferContentTypeForUriAndMimeType(android.net.Uri.parse(input.uri), input.mimeType) == C.CONTENT_TYPE_OTHER
    // Media3 gives up after 8 s, but a torrent read can wait for peers and a live server can be quiet for 20 s between bursts.
    private val quietMillis = if (input.localTorrent) LOCAL_TORRENT_READ_TIMEOUT_MS else LIVE_READ_TIMEOUT_MS.takeIf { plainLive }
    private val streamSeeking = StreamSeeking(media3DataSourceFactory(context, input.headers, quietMillis, loaded),
        startUs = audioClockStart(input.positionMillis) * 1_000, readsTheEnd = !input.localTorrent, avi, ::note)
    private val local = input.uri.startsWith("file:")
    private val extractors = if (local) localFileExtractors(::note, { file = it }, avi, ::mediaExtractors)
        else streamSeeking.extractors(mediaExtractors(matroskaFlags = 0))
    private val liveConnections = if (plainLive) LiveConnections(streamSeeking.sources, input.lastLivePicture, input.stats, ::note) else null
    private val sources = if (local) DataSource.Factory { PartialFileSource(streamSeeking.sources.createDataSource()) } else liveConnections?.sources ?: streamSeeking.sources
    private val sourceFactory = DefaultMediaSourceFactory(sources, extractors)
        .setSubtitleParserFactory(subtitleParsers)
    private var reportedHiddenEvents = 0
    @Volatile private var speed = 1f
    val player: ExoPlayer = ExoPlayer.Builder(context, media3RendererFactory(context, input.offsets, { speed },
        audioApplied = { request -> scope.launch { if (!closed) input.offsets.audioRendered(request) } },
        embeddedApplied = { request -> scope.launch {
            if (!closed && libass?.embeddedActive != true && !input.subtitleSync.ui.value.providerSelected)
                input.subtitleSync.rendered(request, titlePositionMillis() * 1000)
        } }, ready = subtitleCapture::set))
        .setTrackSelector(media3TrackSelector(context))
        .setMediaSourceFactory(sourceFactory)
        .setStuckPlayingNotEndingTimeoutMs(LONGEST_PAST_THE_LENGTH_MS)
        .build()
    private val subtitleAnalysis = AndroidSubtitleSyncWorker(scope, input.subtitleSync, subtitleCapture::get, subtitleDelivery, input.diagnostics, audioDelayUs = { input.offsets.audioUi.value.appliedUs })
    private val mediaSession = AndroidMediaSession(application, player, titleClock = { position, duration ->
        input.mediaProgress(position, duration, windowOffsetMillis())
    }, seek = { position ->
        if (!closed && seekable) scope.launch { seek(position) }
    }, skip = { deltaMillis ->
        if (!closed) scope.launch { skip(deltaMillis) }
    })
    // A television has no lock screen or notification shade, and its transport keys already reach the player screens.
    private val systemControls = context.resources.configuration.uiMode and
        Configuration.UI_MODE_TYPE_MASK != Configuration.UI_MODE_TYPE_TELEVISION
    var view: PlayerView? = null
        set(value) { field = value; subtitles.bind(value); captionStyle.attach(value?.subtitleView) }
    var activity: android.app.Activity? = null
        set(value) { field = value; if (value != null) retryFrameRate() }
    private val television = context.resources.configuration.uiMode and
        Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
    private val frameRateSwitcher = AndroidDisplayFrameRate()
    private var pendingFrameRate: Float? = null
    private var frameRateChecked = false
    private var holdingForFrameRate = false
    private var frameRateResume = false
    private var settingHold = false
    private var askedToPlay = false
    private val tracks = Media3Tracks(player, input, ::pause, ::emit)
    private val captionStyle = Media3CaptionStyle(captionLook(input.preferences))
    private val subtitles = Media3ProviderSubtitles(player, input, scope, tracks, captionStyle, ::titlePositionMillis, libass, cleanedSubtitles) { error, chosen ->
        input.controlFailed(PlaybackControl.Track, error.controlCause(), if (chosen) ::emit else null)
    }
    // The picture the TV is showing, scaled into a 32x18 frame: one GPU capture per sample, off the main thread.
    private val slateDetector = ErrorSlateDetector(input.durationMillis)
    private val slateBitmap = Bitmap.createBitmap(SlateSampleWidth, SlateSampleHeight, Bitmap.Config.ARGB_8888)
    private val slatePixels = IntArray(SlateSampleBytes)
    private var slateSampling = false
    private var slateFailures = 0
    private var audioDecoder = "pending"
    private var videoDecoder = "pending"
    private var presented = false
    private var started = false
    private var seeking = false
    private var jump: Jump? = null
    private var playedFrom: Long? = null
    private var restartWaits = false
    private var closed = false
    private var opened = false
    private var sessionMetadata: MediaMetadata = MediaMetadata.EMPTY
    private var mediaTransitions = 0
    private var liveEdgeRecoveries = 0
    private var lastBuffered: List<BufferedRange>? = null
    private var lastStartup: Float? = null
    private var timelineReports = 0
    private var seekingNoted = false
    private val window = Timeline.Window()
    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY || state == Player.STATE_ENDED) started = true
            if (state == Player.STATE_READY && soundOnly()) present(android.os.SystemClock.elapsedRealtime())
            status()
        }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (holdingForFrameRate && !settingHold) frameRateResume = playWhenReady
            val fromOutside = playWhenReady != askedToPlay
            askedToPlay = playWhenReady
            if (playWhenReady) restartNow()
            if (fromOutside && waiting()) emit(PlayerFact.PauseChanged(!playWhenReady))
            status()
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { mediaTransitions++ }
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            updateSubtitleDelivery()
            if (input.diagnostics != null && !timeline.isEmpty && timelineReports++ < 5) {
                val value = timeline.getWindow(player.currentMediaItemIndex, Timeline.Window())
                input.diagnostics.invoke("timeline_default_ms=${value.defaultPositionMs} timeline_position_ms=${player.currentPosition} timeline_offset_ms=${value.positionInFirstPeriodMs} timeline_placeholder=${value.isPlaceholder} timeline_live=${value.isLive} timeline_dynamic=${value.isDynamic}")
            }
        }
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) seeking = true
            playedFrom = null
            input.subtitleSync.discontinuity()
            input.diagnostics?.invoke("discontinuity_reason=$reason discontinuity_old_ms=${oldPosition.positionMs} discontinuity_new_ms=${newPosition.positionMs}")
        }
        override fun onTracksChanged(value: Tracks) { tracks.changed(); tracks.holdAudio(); subtitles.autoSelect(input.providerSubtitles.value); noteSeeking() }
        override fun onPlayerError(error: PlaybackException) {
            val refused = jump
            jump = null
            if (refused != null && streamSeeking.looksUpPlaces && error.errorCode in READ_ERRORS) return playOn(refused, error.cause ?: error)
            val detail = media3FailureDetail(error)
            val summary = listOfNotNull(detail.code, detail.status?.let { "status=$it" }, detail.detail).joinToString(" ")
            reportNativePlaybackFailure("Media3 playback error: $summary")
            input.diagnostics?.invoke("playback_error=$summary live=${input.live}")
            if (input.live && error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && liveEdgeRecoveries++ < LIVE_EDGE_RECOVERY_LIMIT) {
                player.seekToDefaultPosition()
                player.prepare()
                return
            }
            val fact = media3FailureFact(error, input.viewing.moved && file?.end?.damagedAt(player.currentPosition) != true)
            if (fact == PlayerFact.Stuck && (media3DecodeFailure(error) || media3SoundOutputFailure(error)) && restarts()) return
            input.failureDetail = detail
            emit(fact)
        }
        override fun onSurfaceSizeChanged(width: Int, height: Int) { if (width != 0) restartNow() }
        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) { speed = playbackParameters.speed; properties() }
        override fun onVolumeChanged(volume: Float) = properties()
    }
    init {
        player.volume = input.initialVolume.coerceIn(0f, 1f)
        player.setPlaybackSpeed(input.chosenSpeed.toFloat())
        libass?.attach(player)
        input.offsets.supports(audio = true, subtitles = true)
        input.subtitleSync.configureRoute(if (television) SubtitleSyncRoute.AndroidTelevisionPcm else SubtitleSyncRoute.AndroidPhonePcm)
        input.monitorTimingRequests(scope)
        if (systemControls) AndroidMediaSessions.publish(application, mediaSession.session)
        val selection = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(input.preferences.preferred_audio_language)
            .setPreferredTextLanguage(input.preferences.preferred_subtitle_language)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, input.automaticSubtitles.value.subtitleMode != "always")
        input.preferences.max_quality_height?.takeIf { it > 0 }?.let { selection.setMaxVideoSize(Int.MAX_VALUE, it) }
        player.trackSelectionParameters = selection.build()
        if (television && input.preferences.match_frame_rate) {
            player.setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
        }
        player.setAudioAttributes(Media3MovieAudioAttributes, true)
        player.setHandleAudioBecomingNoisy(true)
        player.addListener(listener)
        player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onRenderedFirstFrame(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                output: Any, renderTimeMs: Long) = present(renderTimeMs)
            override fun onAudioDecoderInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) { audioDecoder = decoderName; input.stats.decoders(null, decoderName) }
            override fun onVideoDecoderInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) { videoDecoder = decoderName; input.stats.decoders(decoderName, null) }
            override fun onAudioSinkError(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                audioSinkError: Exception) { input.diagnostics?.invoke("audio_sink_error=${audioSinkError.javaClass.simpleName}") }
            override fun onVideoInputFormatChanged(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                format: Format, decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
                if (!frameRateChecked && format.frameRate.isFinite() && format.frameRate > 0f) {
                    pendingFrameRate = format.frameRate
                    retryFrameRate()
                }
            }
            override fun onDroppedVideoFrames(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                droppedFrames: Int, elapsedMs: Long) = input.stats.droppedFrames(droppedFrames)
            override fun onBandwidthEstimate(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) = input.stats.throughput(bitrateEstimate)
        })
    }
    fun open(paused: Boolean) {
        if (opened) {
            ask(!paused)
            progress(); properties(); tracks.changed(); status()
            if (presented) emit(PlayerFact.Presentation(PresentationProof.NativeRendererPresented, exact = false, statesEnd = statesItsEnd()))
            return
        }
        opened = true
        input.diagnostics?.invoke("opening_position_ms=${input.positionMillis} opening_timeline_offset_ms=${input.timelineOffsetMillis} opening_live=${input.live}")
        input.diagnostics?.invoke("subtitle_ass_renderer=${if (libass != null) "libass" else "media3_fallback"}")
        if (libass?.failed != true) input.stats.subtitleRenderer(if (libass != null) "libass" else "media3_fallback")
        input.diagnostics?.invoke("ffmpeg_audio_available=${androidx.media3.decoder.ffmpeg.FfmpegLibrary.isAvailable()} ffmpeg_version=${androidx.media3.decoder.ffmpeg.FfmpegLibrary.getVersion()}")
        emit(PlayerFact.Status("Opening"))
        val item = MediaItem.Builder().setUri(input.uri).setMimeType(input.mimeType).setMediaMetadata(sessionMetadata)
        if (input.live) item.setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(LIVE_TARGET_OFFSET_MS).build())
        val source = sourceFactory.createMediaSource(item.build())
        subtitleTimelineEligible = source is androidx.media3.exoplayer.source.ProgressiveMediaSource &&
            !input.live && input.timelineOffsetMillis == 0L
        subtitleDelivery.value = subtitleTimelineEligible
        if (input.live) player.setMediaSource(source, true)
        else player.setMediaSource(if (source is HlsMediaSource) TitleHlsMediaSource(source) else source, audioClockStart(input.positionMillis))
        ask(!paused)
        player.prepare()
        properties()
    }
    private fun mediaExtractors(matroskaFlags: Int): ExtractorsFactory = DefaultExtractorsFactory().setMatroskaExtractorFlags(matroskaFlags)
        .setSubtitleParserFactory(subtitleParsers).let { libass?.extractors(it, matroskaFlags, pictures::found) ?: it }
        .let { pictures.noticedBy(it, subtitleParsers, matroskaFlags) }
    private fun soundOnly() = !pictures.any && !player.currentTracks.containsType(C.TRACK_TYPE_VIDEO) &&
        player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
    private fun present(atMillis: Long) {
        if (presented) return
        presented = true
        reportTvAudio()
        stall()
        progress()
        emit(PlayerFact.Presentation(PresentationProof.NativeRendererPresented, atNanos = atMillis * 1_000_000L, exact = false, statesEnd = statesItsEnd()))
    }
    private fun statesItsEnd() = player.statesItsEnd(player.currentMediaItemIndex, window)
    private fun stall() {
        if (player.playbackState == Player.STATE_READY) { seeking = false; liveEdgeRecoveries = 0 }
        if (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED) jump = null
        input.stats.stalled(!closed && presented && !seeking && player.playWhenReady && player.playbackState == Player.STATE_BUFFERING)
    }
    private fun waiting() = !closed && player.playerError == null && player.playbackState == Player.STATE_BUFFERING && !atTheCut()
    private fun ask(play: Boolean) { askedToPlay = play; player.playWhenReady = play }
    private fun status() {
        updateSubtitleDelivery()
        stall()
        if (closed || player.playerError != null || atTheCut()) return
        if (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED) progress()
        liveConnections?.let { input.repeats = it.repeats }
        emit(PlayerFact.Status(when {
            ended() -> "Ended"
            player.playbackState == Player.STATE_BUFFERING -> "Buffering"
            player.playbackState == Player.STATE_READY -> if (player.playWhenReady) "Playing" else "Paused"
            else -> "Opening"
        }))
    }
    fun progress() {
        if (closed || player.playbackState == Player.STATE_IDLE || atTheCut()) return
        if (player.playWhenReady && player.playbackState == Player.STATE_READY && ended()) player.pause()
        sampleSlate()
        stall()
        liveConnections?.follow(player) { sourceFactory.createMediaSource(requireNotNull(player.currentMediaItem)) }
        noteMovement()
        emit(place())
        input.stats.bufferedAhead(player.totalBufferedDuration)
        input.stats.sourceBitrate(player.videoFormat?.bitrate?.takeIf { it != Format.NO_VALUE }?.toLong())
        if (player.playbackState == Player.STATE_BUFFERING) emit(working())
        // Media3 reports one buffered end: the media it holds from the playhead forward.
        if (input.live) return
        val buffered = input.mediaBuffered(listOf(BufferedRange(player.currentPosition, player.bufferedPosition)), windowOffsetMillis()).ranges
        if (buffered != lastBuffered) { lastBuffered = buffered; emit(PlayerFact.Buffered(buffered)) }
        if (!presented) startup()
    }
    private fun noteMovement() {
        val position = titlePositionMillis()
        val from = playedFrom ?: position.takeIf { player.isPlaying }?.also { playedFrom = it } ?: return
        // Media3 estimates the position between updates, so it runs a little ahead before anything has played.
        if (position - from >= MOVED_MS && (presented || !player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO))) input.viewing.moved = true
    }
    private fun restarts(): Boolean {
        if (input.live) return false
        // Another app may hold the decoder while this one is paused or behind it.
        if (!player.playWhenReady) { restartWaits = true; return true }
        if (!input.viewing.restartsAt(titlePositionMillis())) return false
        restart()
        return true
    }
    private fun restartNow() {
        if (!restartWaits || closed) return
        restartWaits = false
        restart()
    }
    private fun restart() {
        note("device_restart_ms=${titlePositionMillis()}")
        // The gateway drops the parts it has served: prepared again, its playlist counts from the first one left.
        val reopen = input.remoteRestart ?: return player.prepare()
        reportPlace()
        reopen(!player.playWhenReady)
    }
    private val sourceEnd get() = if (input.live) null else (file?.end ?: streamSeeking.end)?.reached
    private fun atTheCut(): Boolean {
        if (cutShort) return true
        val end = sourceEnd?.takeIf { it.cut }?.millis ?: return false
        if (player.currentPosition < end && player.playbackState != Player.STATE_ENDED) return false
        // At a clock reset the player can end before or after the last readable sample.
        val place = place(end)
        cutShort = true
        player.pause()
        note("${if (local) "local_file" else "stream"}_ends_ms=$end")
        if (local) emit(PlayerFact.CutShort(place.positionMillis)) else {
            input.failureDetail = PlaybackErrorDetail(SOURCE_CUT)
            emit(place)
            emit(PlayerFact.Failed)
        }
        return true
    }
    private fun ended(): Boolean {
        if (player.playbackState == Player.STATE_ENDED) return true
        val end = sourceEnd?.millis ?: return false
        return player.currentPosition >= end && player.duration > end + LAST_PICTURE_MS
    }
    private fun working(): PlayerFact.Working {
        val counters = player.videoDecoderCounters ?: player.audioDecoderCounters
        counters?.ensureUpdated()
        val ahead = player.totalBufferedDuration
        return PlayerFact.Working(loaded.value,
            counters?.run { renderedOutputBufferCount + skippedOutputBufferCount + droppedBufferCount + skippedInputBufferCount }?.toLong() ?: 0,
            fed = ahead >= MEDIA3_FED_MS * speed || ahead > 0 && !player.isLoading,
            silentMillis = answers.silentMillis(player.playbackLooper))
    }
    // Media3's DefaultLoadControl starts playback once this much sits ahead of the playhead.
    private fun startup() {
        val ahead = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0)
        val fraction = (ahead.toFloat() / MEDIA3_START_BUFFER_MS).coerceIn(0f, 1f)
        if (fraction != lastStartup) { lastStartup = fraction; emit(PlayerFact.Startup(fraction)) }
    }
    private fun slateWindowEligible(): Boolean {
        val timeline = player.currentTimeline
        return !input.live && !timeline.isEmpty && staticMediaWindow(timeline.getWindow(player.currentMediaItemIndex, window))
    }

    private fun sampleSlate() {
        if (slateDetector.done || slateFailures >= SLATE_SAMPLE_FAILURE_LIMIT || slateSampling || !player.playWhenReady || player.playbackState != Player.STATE_READY) return
        if (!slateWindowEligible()) return
        val position = titlePositionMillis()
        val mediaDuration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        if (!slateDetector.due(position, mediaDuration)) return
        val surfaceView = view?.videoSurfaceView as? SurfaceView ?: return
        slateSampling = true
        try {
            PixelCopy.request(surfaceView, slateBitmap, { result ->
                slateSampling = false
                if (closed || !slateWindowEligible() || player.duration != mediaDuration) return@request
                if (result != PixelCopy.SUCCESS) { slateFailures++; return@request }
                slateBitmap.getPixels(slatePixels, 0, SlateSampleWidth, 0, 0, SlateSampleWidth, SlateSampleHeight)
                val format = player.videoFormat
                if (slateDetector.take(position, mediaDuration, graySample(slatePixels),
                        slateLowBitrate(format?.bitrate?.toLong(), format?.width ?: 0, format?.height ?: 0))) {
                    input.diagnostics?.invoke("error_slate=probable position_ms=$position bitrate=${format?.bitrate} size=${format?.width}x${format?.height}")
                    emit(PlayerFact.ProbableErrorSlate)
                }
            }, Handler(Looper.getMainLooper()))
        } catch (error: Exception) {
            slateSampling = false
            slateFailures = SLATE_SAMPLE_FAILURE_LIMIT
        }
    }

    private fun windowOffsetMillis(): Long = if (input.live || player.currentTimeline.isEmpty) 0 else
        player.currentTimeline.getWindow(player.currentMediaItemIndex, window).positionInFirstPeriodMs.coerceAtLeast(0)
    private fun updateSubtitleDelivery() {
        val timeline = player.currentTimeline
        subtitleDelivery.value = subtitleTimelineEligible && !timeline.isEmpty &&
            staticMediaWindow(timeline.getWindow(player.currentMediaItemIndex, window)) &&
            player.playbackState == Player.STATE_READY && player.playerError == null
    }
    private fun titlePositionMillis(): Long = input.mediaProgress(player.currentPosition, null, windowOffsetMillis()).positionMillis
    val seekable: Boolean get() = !input.live
    private fun cannotSeek(): Boolean {
        if (input.live || input.remoteSeek != null || player.currentTimeline.isEmpty) return false
        val known = player.currentTimeline.getWindow(player.currentMediaItemIndex, window)
        return !known.isPlaceholder && !known.isSeekable
    }
    private fun noteSeeking() {
        if (seekingNoted || input.live || player.currentTracks.isEmpty) return
        seekingNoted = true
        val container = player.currentTracks.groups.firstNotNullOfOrNull { it.getTrackFormat(0).containerMimeType }
        note("container=$container seekable=${!cannotSeek()} reopens_to_seek=${input.remoteSeek != null} local_file=$local")
    }
    private fun note(line: String) {
        noteNativePlayback(line)
        input.diagnostics?.invoke(line)
    }
    suspend fun skip(deltaMillis: Long) {
        if (!seekable) return
        val progress = input.mediaProgress(player.currentPosition, player.duration.takeIf { it != C.TIME_UNSET && it > 0 }, windowOffsetMillis())
        val target = (lookupTarget ?: progress.positionMillis) + deltaMillis
        seek(seekLanding(target, progress.positionMillis, input.seekLimit(progress.durationMillis)))
    }
    private suspend fun seek(titleMillis: Long) {
        input.place.sought(titleMillis, chosen = true)
        command(PlayerCommand.Seek(titleMillis))
    }
    // Audio starts this much earlier in the media so the shifted clock lands the picture on the requested frame.
    private fun audioClockStart(mediaMillis: Long): Long =
        if (input.live) mediaMillis.coerceAtLeast(0) else (mediaMillis - input.offsets.audioUs / 1000).coerceAtLeast(0)
    private fun properties() = emit(PlayerFact.Properties(player.volume, player.playbackParameters.speed.toDouble(), captionStyle.look.scale))
    suspend fun command(command: PlayerCommand) {
        try { when (command) {
            is PlayerCommand.Seek -> {
                lookup?.cancel()
                lookupTarget = null
                if (cannotSeek()) { input.place.refused(); throw UnseekableMedia() }
                slateDetector.reset()
                if (input.remoteSeek != null) { seeking = true; input.remoteSeek.invoke(command.positionMillis) }
                else seekLocally(command, audioClockStart(input.mediaSeekPosition(command.positionMillis, windowOffsetMillis())))
            }
            is PlayerCommand.Volume -> player.volume = command.value.coerceIn(0f, 1f)
            is PlayerCommand.Speed -> player.setPlaybackSpeed(command.value.toFloat().coerceIn(.25f, 2f))
            is PlayerCommand.SelectTrack -> {
                if (command.kind == PlaybackTrackKind.Subtitle) subtitles.select(command.id, command.providerRestore)
                else tracks.select(command.kind, command.id)
            }
        } } catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (error: Exception) { input.controlFailed(command.control, error.controlCause(), command.failureObserver(::emit)) }
    }
    private fun jump(command: PlayerCommand.Seek, mediaMillis: Long) {
        jump = Jump(command, jump?.fromMillis ?: player.currentPosition)
        seeking = true
        player.seekTo(mediaMillis)
        restartNow()
    }
    private fun playOn(refused: Jump, cause: Throwable) {
        player.seekTo(refused.fromMillis)
        player.prepare()
        refuse(refused.command, cause)
    }
    private fun refuse(command: PlayerCommand.Seek, cause: Throwable = UnseekableMedia()) {
        input.place.refused()
        input.controlFailed(command.control, cause.controlCause(), command.failureObserver(::emit))
    }
    // Media3 lands every jump past the length it has just before that length.
    private fun landsTooEarly(mediaMillis: Long): Boolean {
        val listed = player.duration
        return listed != C.TIME_UNSET && mediaMillis > listed && (player.currentPosition > listed || input.length.disproves(listed))
    }
    private fun seekLocally(command: PlayerCommand.Seek, mediaMillis: Long) {
        if (landsTooEarly(mediaMillis) || !avi.reaches(mediaMillis * 1_000)) return refuse(command)
        val places = file?.places ?: return jump(command, mediaMillis)
        lookupTarget = command.positionMillis
        lookup = scope.launch {
            val reaches = try { places.reaches(mediaMillis * 1_000) } catch (_: IOException) { false }
            lookupTarget = null
            if (closed) return@launch
            if (reaches) jump(command, mediaMillis) else refuse(command)
        }
    }
    fun sessionMetadata(metadata: MediaSessionMetadata?) {
        val value = media3Metadata(metadata) ?: MediaMetadata.EMPTY
        if (value == sessionMetadata) return
        sessionMetadata = value
        if (opened && !closed) mediaSession.metadata(value)
    }
    fun restyle(look: CaptionLook) {
        if (look == captionStyle.look) return
        subtitles.look(look)
        properties()
    }
    fun subtitleClearance(top: Int?) = subtitles.clearance(top)
    fun sourcesChanged(values: List<SubtitleCandidate>) { tracks.changed(); subtitles.sourcesChanged(values) }
    private fun reportTvAudio() {
        val diagnostic = tvPlaybackAttempt?.takeUnless { closed } ?: return
        val current = player.currentTracks
        val selection = when {
            current.groups.isEmpty() -> TvAudioSelection.UNKNOWN
            current.isTypeSelected(C.TRACK_TYPE_AUDIO) -> TvAudioSelection.SELECTED
            else -> TvAudioSelection.NOT_SELECTED
        }
        diagnostic.audio(selection, decoderStarted = audioDecoder != "pending", subtitleCapture.get()?.audioOutput ?: TvAudioOutput.UNKNOWN)
    }

    private var diagnosticFrames = 0
    private var diagnosticAt = android.os.SystemClock.elapsedRealtime()
    fun diagnostics() {
        if (closed) return
        reportTvAudio()
        val hidden = cleanedSubtitles.dropped.get()
        if (hidden != reportedHiddenEvents) { reportedHiddenEvents = hidden; input.diagnostics?.invoke("subtitle_ass_hidden_events=$hidden") }
        input.diagnostics?.let { report -> player.videoDecoderCounters?.let { counters ->
            counters.ensureUpdated()
            val now = android.os.SystemClock.elapsedRealtime()
            val frames = counters.renderedOutputBufferCount
            report("engine=Media3 rendered=$frames dropped=${counters.droppedBufferCount} fps=${(frames-diagnosticFrames)*1000.0/(now-diagnosticAt).coerceAtLeast(1)} width=${player.videoFormat?.width} height=${player.videoFormat?.height} source_fps=${player.videoFormat?.frameRate} audio_decoder=$audioDecoder video_decoder=$videoDecoder audio_sink_format=${subtitleCapture.get()?.sinkMimeType} audio_passthrough=${subtitleCapture.get()?.passthrough == true} media_item_transitions=$mediaTransitions window_offset_ms=${windowOffsetMillis()}")
            diagnosticFrames = frames; diagnosticAt = now
        } }
    }
    private fun retryFrameRate() {
        if (frameRateChecked) return
        val rate = pendingFrameRate ?: return
        if (applyFrameRate(rate)) { frameRateChecked = true; pendingFrameRate = null }
    }
    private fun applyFrameRate(frameRate: Float): Boolean {
        if (closed || !television || !input.preferences.match_frame_rate) return false
        val owner = activity ?: return false
        holdingForFrameRate = true
        if (player.playWhenReady) {
            frameRateResume = true
            settingHold = true
            ask(false)
            settingHold = false
        } else {
            frameRateResume = false
        }
        frameRateSwitcher.apply(owner, view?.videoSurfaceView as? SurfaceView, frameRate) { releaseFrameRateHold() }
        return true
    }
    private fun releaseFrameRateHold() {
        if (!holdingForFrameRate) return
        holdingForFrameRate = false
        val resume = frameRateResume
        frameRateResume = false
        if (resume && !closed) {
            settingHold = true
            ask(true)
            settingHold = false
        }
    }
    fun restoreFrameRate() {
        frameRateSwitcher.restore(activity, view?.videoSurfaceView as? SurfaceView)
        if (holdingForFrameRate) {
            holdingForFrameRate = false
            val resume = frameRateResume
            frameRateResume = false
            if (resume && !closed) ask(true)
        }
    }
    fun pause() {
        if (holdingForFrameRate) frameRateResume = false
        ask(false)
    }
    fun play() {
        if (holdingForFrameRate) { frameRateResume = true; return }
        ask(true)
    }
    fun close() {
        if (closed) return
        closed = true; lookup?.cancel(); file?.places?.close(); input.stats.stalled(false); subtitleDelivery.value = false; subtitleAnalysis.close(); player.removeListener(listener); subtitles.close()
        restoreFrameRate()
        if (systemControls) AndroidMediaSessions.withdraw(application, mediaSession.session)
        liveConnections?.leave(player)
        mediaSession.close(); player.release(); libass?.close(); view = null
    }
}

private class UnseekableMedia : Exception()

private val READ_ERRORS = PlaybackException.ERROR_CODE_IO_UNSPECIFIED until PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED

private class Jump(val command: PlayerCommand.Seek, val fromMillis: Long)

@UnstableApi
internal fun staticMediaWindow(window: Timeline.Window): Boolean = window.positionInFirstPeriodUs == 0L &&
    !window.isPlaceholder && !window.isDynamic && !window.isLive

private const val SLATE_SAMPLE_FAILURE_LIMIT = 3

private val media3DecodeFailureCodes = setOf(
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
)

internal fun media3DecodeFailure(error: PlaybackException): Boolean = error.errorCode in media3DecodeFailureCodes

private val media3SoundOutputFailureCodes = setOf(
    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED,
)

internal fun media3SoundOutputFailure(error: PlaybackException): Boolean = error.errorCode in media3SoundOutputFailureCodes

internal fun media3FailureFact(error: PlaybackException, moved: Boolean): PlayerFact = when {
    error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED -> PlayerFact.Stuck
    media3DecodeFailure(error) -> if (moved) PlayerFact.Stuck else PlayerFact.Undecodable
    moved && media3SoundOutputFailure(error) -> PlayerFact.Stuck
    error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT && !stuckOnTheSource(error) -> PlayerFact.Stuck
    else -> PlayerFact.Failed
}

private fun stuckOnTheSource(error: PlaybackException): Boolean = (error.cause as? StuckPlayerException)?.stuckType in setOf(
    StuckPlayerException.STUCK_BUFFERING_NOT_LOADING,
    StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS,
    StuckPlayerException.STUCK_PLAYING_NOT_ENDING,
)

internal fun media3FailureDetail(error: PlaybackException): PlaybackErrorDetail {
    val causes = generateSequence(error.cause) { it.cause }.take(8).toList()
    val status = causes.firstNotNullOfOrNull { (it as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode }
    val parts = buildList {
        (error as? androidx.media3.exoplayer.ExoPlaybackException)?.takeIf { it.type == androidx.media3.exoplayer.ExoPlaybackException.TYPE_RENDERER }?.let { renderer ->
            renderer.rendererName?.let { add("renderer=$it") }
            renderer.rendererFormat?.let { format ->
                format.sampleMimeType?.let { add("format=$it") }
                format.codecs?.let { add("codecs=$it") }
                if (format.width > 0 && format.height > 0) add("size=${format.width}x${format.height}")
            }
        }
        causes.lastOrNull()?.let { add("cause=${it.javaClass.simpleName}") }
    }
    return PlaybackErrorDetail(error.errorCodeName, status, parts.joinToString(";").ifEmpty { null })
}

private const val LOCAL_TORRENT_READ_TIMEOUT_MS = 60_000
private const val LIVE_READ_TIMEOUT_MS = 25_000
private const val LIVE_EDGE_RECOVERY_LIMIT = 3
private const val LIVE_TARGET_OFFSET_MS = 20_000L
private const val MEDIA3_START_BUFFER_MS = 2_500f
private const val LAST_PICTURE_MS = 1_000L
private const val MOVED_MS = 1_000L
private const val LONGEST_PAST_THE_LENGTH_MS = 12 * 60 * 60 * 1_000
private const val MEDIA3_FED_MS = DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
