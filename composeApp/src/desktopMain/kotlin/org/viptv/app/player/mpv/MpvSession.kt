package org.viptv.app.player.mpv

import com.sun.jna.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.viptv.app.player.*
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.desktopVideoOutput
import org.viptv.app.connection.subtitleMode
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal data class MpvState(
    val loaded: Boolean = false, val positionMs: Long = 0, val videoMs: Long = 0, val durationMs: Long? = null,
    val status: String = "Opening", val volume: Float = 1f, val speed: Double = 1.0, val subtitleScale: Float = 1f,
    val audio: List<PlaybackTrack> = emptyList(), val subtitles: List<PlaybackTrack> = emptyList(),
    val width: Int = 0, val height: Int = 0, val hwdec: String = "no", val dropped: Long = 0,
    val sourceFps: Double = 0.0, val buffering: Boolean = false, val error: Int? = null, val transfer: String? = null,
    val bitrate: Long? = null, val startupFill: Float? = null,
    val cacheAheadMs: Long? = null, val cacheBytesPerSecond: Long? = null, val audioCodec: String? = null,
    val videoCodec: String? = null, val audioOutputChannels: String? = null, val readToMs: Long? = null,
    val atPlace: Boolean = false, val picture: MpvPicture = MpvPicture.None, val decodedToMs: Long? = null, val fed: Boolean = false,
    val statesEnd: Boolean = false, val aspect: Double? = null,
) {
    fun work(): PlayerFact.Working? = if (status == "Buffering") PlayerFact.Working(readToMs ?: 0, decodedToMs, fed) else null
}

internal fun mpvAspect(aspect: Double?, rotation: Double?): Double? =
    aspect?.takeIf { it > 0 }?.let { if (rotation?.toInt()?.mod(180) == 90) 1 / it else it }

internal fun mpvSubtitlesOn(audio: List<PlaybackTrack>, preferences: ProfilePreferences): Boolean =
    subtitleModeEnabled(preferences.subtitleMode, preferences.preferred_audio_language, audio.firstOrNull { it.selected }?.language)

// libmpv's 8-digit colour form is #AARRGGBB; sending #RRGGBBAA swaps alpha into the red channel.
internal fun mpvSubtitleColour(value: Int): String = "#%08X".format(value)

internal const val MPV_SOURCE_CUT = -1000

internal class MpvSession(input: PlaybackInput) {
    val api = MpvNative.api
    // The JVM's startup setlocale leaves the host's numeric locale, and libmpv refuses a client unless LC_NUMERIC is "C".
    val handle = run { MpvLocale.requireNumericCLocale(); requireNotNull(api.mpv_create()) }
    private val dispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "mpv-control").apply { isDaemon = true } }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val closing = AtomicBoolean(false)
    private var loaded = false
    private val length = MpvLength()
    private val sourceEnd = MpvSourceEnd()
    private val live = input.live
    private val startMillis = input.positionMillis
    private val declaredMillis = input.durationMillis?.let { it - input.timelineOffsetMillis }
    private var retriedOpening: String? = null
    @Volatile private var error: Int? = null
    val state = MutableStateFlow(MpvState(volume = input.initialVolume.coerceIn(0f, 1f), speed = input.chosenSpeed))
    @Volatile var presentationAllowed = false
    val closed = CompletableDeferred<Unit>()
    val rendererReady = CompletableDeferred<Unit>()
    @Volatile private var toneMappedValue = false
    val toneMapped: Boolean get() = toneMappedValue
    @Volatile var renderPath = MpvRenderPath.Software

    init {
        try {
            fun option(name: String, value: String) = mpvCheck(api.mpv_set_option_string(handle, name, value))
            var unknownSubtitleOptionLogged = false
            // Subtitle styling is best-effort: a runtime that lacks an option must not fail client creation.
            fun subtitleOption(name: String, value: String) {
                val code = api.mpv_set_option_string(handle, name, value)
                if (code == MPV_ERROR_OPTION_NOT_FOUND) {
                    if (!unknownSubtitleOptionLogged) {
                        System.err.println("VIPTV_PLAYER: libmpv does not know option $name")
                        unknownSubtitleOptionLogged = true
                    }
                } else mpvCheck(code)
            }
            option("config", "no"); option("terminal", "no"); option("input-default-bindings", "no")
            api.setOptionalOption(handle, "load-scripts", "no")
            api.setOptionalOption(handle, "osc", "no")
            api.setOptionalOption(handle, "ytdl", "no")
            option("vo", "libmpv"); option("pause", "yes"); option("keep-open", "yes")
            option("volume", (input.initialVolume.coerceIn(0f, 1f) * 100f).toString())
            option("speed", input.chosenSpeed.toString())
            option("audio-channels", "auto-safe")
            option("hwdec", "auto-safe"); option("network-timeout", "30")
            if (!live) option("stream-lavf-o", mpvReconnectOptions(input.isHlsPlaylist()))
            option("cache", "yes"); option("cache-pause-initial", "no")
            option("demuxer-max-bytes", (64L shl 20).toString()); option("demuxer-max-back-bytes", (16L shl 20).toString())
            option("demuxer-readahead-secs", "10"); option("video-timing-offset", "0")
            input.preferences.preferred_audio_language?.let { option("alang", it) }
            option("sub-auto", "no"); option("sid", "no")
            val slang = desktopSubtitleLanguages(input.preferences)
            if (slang.isNotEmpty()) option("slang", slang.joinToString(","))
            mpvCaptionOptions(captionLook(input.preferences)).forEach { (name, value) -> subtitleOption(name, value) }
            if (input.headers.isNotEmpty()) setHeaders(input.headers)
            mpvCheck(api.mpv_initialize(handle))
        } catch (failure: Throwable) {
            api.mpv_terminate_destroy(handle); dispatcher.close(); throw failure
        }
        scope.launch {
            while (isActive && !closing.get()) {
                for (i in 0 until 64) {
                    val event = api.mpv_wait_event(handle, 0.0)
                    when (event.getInt(0)) {
                        0 -> break
                        2 -> event.getPointer(16)?.getPointer(16)?.getString(0, "UTF-8")?.let(::openWithoutRetries)
                        8 -> { loaded = true; api.mpv_request_log_messages(handle, "no") }
                        7 -> event.getPointer(16)?.let { end -> if (end.getInt(0) == 4) error = end.getInt(4) }
                    }
                }
                state.value = snapshot()
                delay(50)
            }
        }
    }

    // The reconnect options also hold the first request, where a refusal has to show at once.
    private fun openWithoutRetries(log: String) {
        val uri = retriedOpening?.takeIf { !loaded && mpvRetriesOpening(log) } ?: return
        retriedOpening = null
        writeProperty("stream-lavf-o", MPV_RECONNECT_READING)
        mpvCheck(api.mpv_command(handle, StringArray(arrayOf("loadfile", uri, "replace"), "UTF-8")))
    }

    fun rendererFailed() { error = -1; state.value = state.value.copy(error = -1, status = "Failed") }

    private fun setHeaders(headers: Map<String, String>) = MpvParams().use { p ->
        val entries = headers.map { (name, value) ->
            require(name.matches(Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) && value.none { it == '\r' || it == '\n' || it == '\u0000' })
            p.text("$name: $value")
        }
        val nodes = p.memory(entries.size * 16L)
        entries.forEachIndexed { i, text -> nodes.setPointer(i * 16L, text); nodes.setInt(i * 16L + 8, 1) }
        val list = p.memory(24).also { it.setInt(0, entries.size); it.setPointer(8, nodes) }
        val node = p.memory(16).also { it.setPointer(0, list); it.setInt(8, 7) }
        mpvCheck(api.mpv_set_option(handle, "http-header-fields", 6, node))
    }

    private fun text(name: String): String? = api.mpv_get_property_string(handle, name)?.let { p ->
        try { p.getString(0, "UTF-8") } finally { api.mpv_free(p) }
    }
    internal fun readText(name: String): String? = text(name)
    private fun number(name: String) = text(name)?.toDoubleOrNull()?.takeIf { it.isFinite() }
    private fun node(name: String): JsonElement = Memory(16).use { p ->
        p.clear()
        if (api.mpv_get_property(handle, name, 6, p) < 0) JsonNull else try { mpvNode(p) } finally { api.mpv_free_node_contents(p) }
    }
    private fun snapshot(): MpvState {
        val atPlace = loaded && text("seeking") == "no"
        val tracks = (node("track-list") as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
        fun list(type: String) = tracks.filter { it["type"]?.jsonPrimitive?.content == type }.mapIndexedNotNull { ordinal, track ->
            val id = track["id"]?.jsonPrimitive?.intOrNull ?: return@mapIndexedNotNull null
            val title = track["title"]?.jsonPrimitive?.contentOrNull
            val language = track["lang"]?.jsonPrimitive?.contentOrNull
            val selected = track["selected"]?.jsonPrimitive?.booleanOrNull == true
            val option = if (type == "sub") embeddedSubtitleTrack(id, ordinal + 1, title, language, selected,
                track["forced"]?.jsonPrimitive?.booleanOrNull == true, track["default"]?.jsonPrimitive?.booleanOrNull == true)
            else audioTrack(id, ordinal + 1, title, language, track["demux-channel-count"]?.jsonPrimitive?.intOrNull, selected)
            val stream = track["ff-index"]?.jsonPrimitive?.intOrNull?.takeIf { it >= 0 }
            option.copy(timingIdentity = stream?.let { "exact:mpv:$type:$it" })
        }
        val buffering = text("paused-for-cache") == "yes"
        val duration = number("duration")
        val reading = node("demuxer-cache-state") as? JsonObject
        val readTo = reading?.get("cache-end")?.jsonPrimitive?.doubleOrNull
        val lastByte = number("stream-pos")?.toLong()
        sourceEnd.observe(number("file-size")?.toLong())
        val ahead = number("demuxer-cache-duration")?.let { (it * 1000).toLong() }
        val readWhole = reading?.get("eof")?.jsonPrimitive?.booleanOrNull == true &&
            sourceEnd.mayBeReadWhole(lastByte, reading["fw-bytes"]?.jsonPrimitive?.longOrNull ?: 0)
        val known = if (loaded) length.of(duration, readTo, atEnd = readWhole)?.let { (it * 1000).toLong() } else null
        val ended = loaded && text("eof-reached") == "yes"
        val before = state.value.let { if (it.loaded) it else it.copy(positionMs = startMillis, videoMs = startMillis) }
        if (ended && error == null && sourceEnd.isCut(before.positionMs, readTo?.let { (it * 1000).toLong() }, lastByte, known ?: declaredMillis))
            error = MPV_SOURCE_CUT
        // At a cut mpv's own position may already be the end of the title.
        val kept = before.takeIf { error == MPV_SOURCE_CUT }
        return MpvState(loaded, kept?.positionMs ?: ((number("time-pos") ?: 0.0) * 1000).toLong(),
            kept?.videoMs ?: ((number("video-pts") ?: number("time-pos") ?: 0.0) * 1000).toLong(),
            if (kept != null) kept.durationMs else known,
            when { error != null -> "Failed"; !loaded -> "Opening"; ended -> "Ended"; buffering || !atPlace -> "Buffering"; text("pause") == "yes" -> "Paused"; else -> "Playing" },
            ((number("volume") ?: 100.0) / 100).toFloat(), number("speed") ?: 1.0, (number("sub-scale") ?: 1.0).toFloat(),
            list("audio"), list("sub"), number("video-params/w")?.toInt() ?: 0, number("video-params/h")?.toInt() ?: 0,
            text("hwdec-current") ?: "no", number("frame-drop-count")?.toLong() ?: 0, number("container-fps") ?: 0.0, buffering, error,
            text("video-params/gamma"), number("video-bitrate")?.toLong(),
            number("cache-buffering-state")?.takeIf { buffering || atPlace }?.let { (it / 100).toFloat().coerceIn(0f, 1f) },
            ahead, number("cache-speed")?.toLong(), text("audio-codec-name"),
            text("video-codec"), text("audio-out-params/channels"), length.reading?.takeIf { loaded }?.let { (it * 1000).toLong() },
            atPlace, mpvPicture(tracks, videoOff = text("options/vid") == "no"),
            reading?.get("reader-pts")?.jsonPrimitive?.doubleOrNull?.let { (it * 1000).toLong() },
            readWhole || (ahead ?: 0) >= PLAYBACK_FED_MILLIS,
            statesEnd = sourceEnd.sized && (known != null || text("file-format") != "hls") || known != null && !readWhole,
            aspect = mpvAspect(number("video-params/aspect"), number("video-params/rotate")))
    }
    suspend fun command(vararg args: String) = withContext(dispatcher) {
        check(!closing.get()); require(args.none { '\u0000' in it })
        mpvCheck(api.mpv_command(handle, StringArray(args, "UTF-8")))
    }
    private fun writeProperty(name: String, value: String) {
        check(!closing.get()); mpvCheck(api.mpv_set_property_string(handle, name, value))
    }
    suspend fun property(name: String, value: String) = withContext(dispatcher) { writeProperty(name, value) }
    suspend fun selectPausedSubtitle(id: Int) = withContext(dispatcher) {
        check(!closing.get())
        val buffered = if (text("pause") == "yes" && text("sid") != id.toString()) number("demuxer-cache-duration") else null
        selectBufferedSubtitle(id, buffered, text("sub-delay"), ::writeProperty)
    }
    suspend fun subtitleDelay(microseconds: Long) = withContext(dispatcher) {
        val seconds = microseconds / 1_000_000.0
        writeProperty("sub-delay", seconds.toString())
        check(mpvDelayMatches(seconds, number("sub-delay")))
    }
    suspend fun open(input: PlaybackInput) {
        rendererReady.await()
        if (input.positionMillis > 0) property("start", (input.positionMillis / 1000.0).toString())
        if (!live) withContext(dispatcher) { retriedOpening = input.uri; mpvCheck(api.mpv_request_log_messages(handle, "warn")) }
        command("loadfile", input.uri, "replace")
        val opened = withTimeoutOrNull(35_000) { state.first { it.loaded || it.error != null } }
        checkNotNull(opened) { "Media did not open in time." }
        check(opened.error == null) { "Media open failed with mpv error ${opened.error}." }
    }

    // video-params/gamma arrives with the first decoded frame, so decide before presentation is authorized.
    suspend fun toneMapHdrSource() {
        val transfer = state.first { it.transfer != null || it.error != null || it.atPlace }.transfer ?: return
        if (!mpvNeedsToneMap(transfer)) return
        // The GL path tone maps in mpv's own shaders instead of in a source filter.
        val filter = mpvSourceFilter(renderPath, transfer)
        if (filter != null) command("vf", "set", filter)
        toneMappedValue = true
    }

    // Runs before the render context exists: mpv reads these when it initialises the video output.
    fun applyColourOptions(path: MpvRenderPath) {
        for ((name, value) in mpvColourOptions(path, hdrDisplay = desktopVideoOutput().hdrDisplay)) runCatching { api.mpv_set_property_string(handle, name, value) }
    }
    suspend fun selectedAudio(): Int? = withContext(dispatcher) { number("aid")?.toInt() }
    fun closeAfterRenderer() {
        if (!closing.compareAndSet(false, true)) return
        scope.coroutineContext.cancelChildren()
        CoroutineScope(dispatcher).launch {
            try { api.mpv_terminate_destroy(handle) } finally { dispatcher.close(); closed.complete(Unit) }
        }
    }
}
