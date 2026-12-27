package org.viptv.app.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.time.TimeSource

internal const val AIRPLAY_NOTICE_TEXT = "Couldn't play on the TV. Playing here."
internal const val AIRPLAY_TICK_MILLIS = 500L
internal const val AIRPLAY_LANDING_MILLIS = 20_000L
internal const val AIRPLAY_PICKUP_MILLIS = 10_000L
internal const val AIRPLAY_EARLY_DROP_MILLIS = 5_000L
internal const val AIRPLAY_DROP_MILLIS = 1_000L
internal const val AIRPLAY_LEASE_IDLE_MILLIS = 110_000L
internal const val AIRPLAY_REOPEN_GAP_MILLIS = 60_000L

internal enum class AirPlayPhase { Off, Starting, OnTv, Returning }

internal interface AirPlayElement { fun release() }

internal interface AirPlayVideo {
    val playsHls: Boolean
    val live: Boolean
    val reopens: Boolean
    val wireless: Boolean
    val settled: Boolean
    val placeMillis: Long
    val lengthMillis: Long?
    fun canSeek(placeMillis: Long): Boolean
    fun choose()
    fun loadNative()
    fun loadHls(placeMillis: Long)
    fun resume()
    fun reopen(placeMillis: Long)
    fun landed()
    fun fail()
}

private val monotonicOrigin = TimeSource.Monotonic.markNow()
private val UnnamedTv = ExternalScreen()

@Stable
internal class PlayerAirPlay(private val now: () -> Long = { monotonicOrigin.elapsedNow().inWholeMilliseconds }) {
    var available by mutableStateOf(false)
    var phase by mutableStateOf(AirPlayPhase.Off)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var noticeSerial by mutableStateOf(0L)
        private set
    val active: Boolean get() = phase == AirPlayPhase.Starting || phase == AirPlayPhase.OnTv
    val screen: ExternalScreen? get() = UnnamedTv.takeIf { phase == AirPlayPhase.OnTv }
    val landingMillis: Long? get() = placeMillis.takeIf { active || !landed }

    private var element: AirPlayElement? = null
    private var video: AirPlayVideo? = null
    private var closed = false
    private var placeMillis = 0L
    private var landed = true
    private var confirmed = false
    private var fallExpected = false
    private var fallenMillis: Long? = null
    private var refused = false
    private var waitedMillis = 0L
    private var arrivedAt = 0L
    private var paused = false
    private var pausedAt: Long? = null
    private var leaseLost = false
    private var reopenedAt: Long? = null

    fun choose() {
        refused = false
        video?.choose()
    }

    fun dismissNotice() { notice = null }

    fun keptElement(): AirPlayElement? = element.takeIf { playsOnTv }

    fun mount(element: AirPlayElement, video: AirPlayVideo, paused: Boolean): Boolean {
        val kept = playsOnTv && this.element === element
        if (this.video == null && this.element !== element) this.element?.release()
        this.element = element
        this.video = video
        this.paused = paused
        pausedAt = null
        leaseLost = false
        fallenMillis = null
        placeMillis = video.placeMillis
        if (kept) start(video) else { phase = AirPlayPhase.Off; landed = true; fallExpected = false }
        return kept
    }

    fun unmount(element: AirPlayElement): Boolean {
        if (this.element !== element) return false
        video = null
        if (playsOnTv && !closed) return true
        forget()
        return false
    }

    fun close() {
        closed = true
        if (video != null) return
        val held = element
        forget()
        held?.release()
    }

    fun wirelessChanged(wireless: Boolean) = if (wireless) arrived() else fell()

    fun reportsPause(): Boolean = paused || landed && fallenMillis == null

    fun reports(): Boolean {
        val video = video ?: return true
        if (fallenMillis != null) return false
        if (!landed) {
            if (!video.settled || !video.live && missedLanding(placeMillis, video.placeMillis, video.lengthMillis)) return false
            landed = true
            waitedMillis = 0
            if (phase == AirPlayPhase.Returning) phase = AirPlayPhase.Off
            confirm()
            video.landed()
        }
        if (!active || video.live) return true
        if (video.placeMillis <= 0) return placeMillis <= 0
        if (video.settled) placeMillis = video.placeMillis
        return true
    }

    fun follow(paused: Boolean): Boolean {
        this.paused = paused
        if (paused) {
            pausedAt = pausedAt ?: now()
            return false
        }
        val idle = pausedAt?.let { now() - it >= AIRPLAY_LEASE_IDLE_MILLIS } == true
        pausedAt = null
        val video = video ?: return false
        if (!active || !landed || !video.reopens || !idle && !leaseLost) return false
        leaseLost = false
        video.reopen(placeMillis)
        return true
    }

    fun seeks(placeMillis: Long): Boolean {
        val video = video ?: return false
        val native = active && landed && video.canSeek(placeMillis)
        if (native || !video.reopens) this.placeMillis = placeMillis
        return native
    }

    fun failed(): Boolean {
        val video = video ?: return false
        if (!active) return false
        if (landed && video.reopens && reopenedAt?.let { now() - it < AIRPLAY_REOPEN_GAP_MILLIS } != true) {
            if (paused) { leaseLost = true; return true }
            reopenedAt = now()
            video.reopen(placeMillis)
            return true
        }
        if (!video.playsHls) return false
        back(video, failed = true)
        return true
    }

    fun tick(elapsedMillis: Long) {
        val video = video ?: return
        fallenMillis?.let { fallen ->
            if (fallen + elapsedMillis >= AIRPLAY_DROP_MILLIS)
                return back(video, failed = phase == AirPlayPhase.Starting || now() - arrivedAt < AIRPLAY_EARLY_DROP_MILLIS)
            fallenMillis = fallen + elapsedMillis
        }
        reports()
        if (paused || phase == AirPlayPhase.Off || phase == AirPlayPhase.OnTv) return
        if (phase == AirPlayPhase.Returning && !video.settled) return
        waitedMillis += elapsedMillis
        if (waitedMillis < if (landed) AIRPLAY_PICKUP_MILLIS else AIRPLAY_LANDING_MILLIS) return
        waitedMillis = 0
        if (phase == AirPlayPhase.Returning) video.fail() else back(video, failed = true)
    }

    private val playsOnTv: Boolean get() = active && fallenMillis == null

    private fun arrived() {
        val flickered = fallenMillis != null
        fallExpected = false
        fallenMillis = null
        val video = video
        if (active) {
            confirmed = true
            confirm()
            if (flickered) video?.resume()
            return
        }
        if (video == null || refused && video.playsHls) return
        if (landed) placeMillis = video.placeMillis
        if (video.playsHls) { start(video); video.loadNative() }
        else { phase = AirPlayPhase.OnTv; arrivedAt = now() }
    }

    private fun fell() {
        // WebKit reports the TV as gone after every load made while it was on, and again as there once the new media plays on it.
        if (fallExpected) { fallExpected = false; return }
        if (active) fallenMillis = 0 else refused = false
    }

    private fun start(video: AirPlayVideo) {
        phase = AirPlayPhase.Starting
        confirmed = false
        load(video)
    }

    private fun back(video: AirPlayVideo, failed: Boolean) {
        fallenMillis = null
        if (failed) {
            refused = video.playsHls
            notice = AIRPLAY_NOTICE_TEXT
            noticeSerial++
        }
        phase = AirPlayPhase.Returning
        load(video)
        if (video.playsHls) video.loadHls(placeMillis) else { video.resume(); reports() }
    }

    private fun load(video: AirPlayVideo) {
        landed = false
        waitedMillis = 0
        fallExpected = fallExpected || video.wireless
    }

    private fun confirm() {
        if (phase != AirPlayPhase.Starting || !landed || !confirmed) return
        phase = AirPlayPhase.OnTv
        arrivedAt = now()
    }

    private fun forget() {
        element = null
        phase = AirPlayPhase.Off
        landed = true
        fallenMillis = null
        fallExpected = false
    }
}

internal val LocalPlayerAirPlay = staticCompositionLocalOf<PlayerAirPlay?> { null }

internal fun List<PlaybackTrack>.like(wanted: PlaybackTrack?): PlaybackTrack? {
    if (wanted == null) return null
    val language = languageCode(wanted.language)
    val spoken = filter { languageCode(it.language) == language }
    return spoken.firstOrNull { it.name == wanted.name } ?: spoken.firstOrNull().takeIf { language != null }
}
