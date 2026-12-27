package org.viptv.app.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal const val AIRPLAY_NOTICE_TEXT = "Couldn't play on the TV. Playing here."
internal const val AIRPLAY_EARLY_DROP_MILLIS = 5_000L

internal enum class BrowserPlaybackEngine { Hls, Native }
internal enum class BrowserAirPlayPhase { Idle, SwappingNative, NativeAirPlay, ReturningHls }
internal enum class AirPlaySubtitleMode { Off, Provider, Playlist }
internal enum class AirPlaySeek { Ordinary, Native, Reopen }

internal data class AirPlayAudio(val language: String? = null, val name: String? = null)

internal data class AirPlaySubtitle(
    val mode: AirPlaySubtitleMode = AirPlaySubtitleMode.Off,
    val language: String? = null,
    val name: String? = null,
    val providerId: String? = null,
)

internal data class AirPlayCarry(
    val placeMillis: Long?,
    val paused: Boolean,
    val speed: Double,
    val volume: Float,
    val muted: Boolean,
    val audio: AirPlayAudio = AirPlayAudio(),
    val subtitle: AirPlaySubtitle = AirPlaySubtitle(),
)

internal sealed interface AirPlayAction {
    data class SwapToNative(val input: PlaybackInput, val carry: AirPlayCarry) : AirPlayAction
    data class ReturnToHls(val input: PlaybackInput, val carry: AirPlayCarry, val notice: Boolean) : AirPlayAction
    data class LoadNativeInput(val input: PlaybackInput, val carry: AirPlayCarry) : AirPlayAction
}

internal class BrowserElementLifetime {
    var active by mutableStateOf(false)
        private set
    var pinnedKey by mutableStateOf<String?>(null)
        private set
    var keptInputId by mutableStateOf<String?>(null)
        private set

    fun keyFor(inputId: String): String {
        val keep = active || keptInputId == inputId
        val pinned = pinnedKey
        return if (keep && pinned != null) pinned else inputId
    }

    fun activate(key: String) {
        if (active) return
        pinnedKey = key
        keptInputId = null
        active = true
    }

    fun deactivate(inputId: String) {
        if (!active) return
        active = false
        keptInputId = inputId
    }

    fun forInput(inputId: String) {
        if (!active && keptInputId != null && keptInputId != inputId) {
            keptInputId = null
            pinnedKey = null
        }
    }
}

internal class BrowserAirPlay(private val nowMillis: () -> Long = { 0L }) {
    var supported: Boolean = false
        private set
    var available: Boolean = false
        private set
    var active: Boolean = false
        private set
    var phase: BrowserAirPlayPhase = BrowserAirPlayPhase.Idle
        private set
    var engine: BrowserPlaybackEngine = BrowserPlaybackEngine.Hls
        private set
    var input: PlaybackInput? = null
        private set
    var lastGoodNativeMillis: Long? = null
        private set
    var swapTargetMillis: Long? = null
        private set
    var nativePaused: Boolean = false
        private set
    private var carried: AirPlayCarry? = null
    private var swappedFromHls = false
    private var activatedAtMillis = 0L
    private var nativeLanded = true
    private var metadataSeen = true
    private var returningLanded = true
    private var returningTargetMillis: Long? = null

    fun setSupported(value: Boolean) {
        supported = value
        if (!value) available = false
    }

    fun setAvailable(value: Boolean) {
        available = supported && value
    }

    fun sourceLoaded(input: PlaybackInput, engine: BrowserPlaybackEngine, startMillis: Long?, paused: Boolean) {
        this.input = input
        this.engine = engine
        nativePaused = paused
        if (active) return
        phase = BrowserAirPlayPhase.Idle
        swappedFromHls = false
        carried = null
        swapTargetMillis = null
        returningTargetMillis = null
        nativeLanded = true
        returningLanded = true
        metadataSeen = true
        lastGoodNativeMillis = startMillis
    }

    fun inputChanged(input: PlaybackInput, paused: Boolean, carry: AirPlayCarry): AirPlayAction? {
        this.input = input
        nativePaused = paused
        if (!active || engine != BrowserPlaybackEngine.Native) return null
        val target = if (input.live) null else input.positionMillis + input.timelineOffsetMillis
        val next = carry.copy(placeMillis = target, paused = paused, speed = input.chosenSpeed)
        carried = next
        swapTargetMillis = target
        lastGoodNativeMillis = null
        nativeLanded = false
        metadataSeen = false
        phase = BrowserAirPlayPhase.SwappingNative
        return AirPlayAction.LoadNativeInput(input, next)
    }

    fun wirelessChanged(
        wireless: Boolean,
        input: PlaybackInput,
        carry: AirPlayCarry,
        nativePaused: Boolean,
    ): AirPlayAction? {
        this.input = input
        this.nativePaused = nativePaused
        if (wireless) {
            if (active) return null
            active = true
            activatedAtMillis = nowMillis()
            val target = if (input.live) null else carry.placeMillis ?: (input.positionMillis + input.timelineOffsetMillis)
            val swapCarry = carry.copy(placeMillis = target)
            carried = swapCarry
            swapTargetMillis = target
            lastGoodNativeMillis = null
            metadataSeen = false
            if (engine == BrowserPlaybackEngine.Native) {
                swappedFromHls = false
                phase = BrowserAirPlayPhase.NativeAirPlay
                nativeLanded = true
                metadataSeen = true
                lastGoodNativeMillis = target
                return null
            }
            swappedFromHls = true
            phase = BrowserAirPlayPhase.SwappingNative
            nativeLanded = false
            return AirPlayAction.SwapToNative(input, swapCarry)
        }
        if (!active) return null
        active = false
        if (phase != BrowserAirPlayPhase.SwappingNative && phase != BrowserAirPlayPhase.NativeAirPlay) return null
        val place = lastGoodNativeMillis ?: carried?.placeMillis
        val early = !nativeLanded || nowMillis() - activatedAtMillis < AIRPLAY_EARLY_DROP_MILLIS
        if (!swappedFromHls) {
            phase = BrowserAirPlayPhase.Idle
            swapTargetMillis = null
            metadataSeen = true
            return null
        }
        val returnCarry = carry.copy(placeMillis = if (input.live) null else place, paused = nativePaused)
        carried = returnCarry
        phase = BrowserAirPlayPhase.ReturningHls
        engine = BrowserPlaybackEngine.Hls
        returningTargetMillis = if (input.live) null else place
        returningLanded = false
        metadataSeen = false
        swapTargetMillis = null
        lastGoodNativeMillis = place
        return AirPlayAction.ReturnToHls(input, returnCarry, notice = early)
    }

    fun reopeningNative(input: PlaybackInput, carry: AirPlayCarry) {
        this.input = input
        val place = lastGoodNativeMillis ?: carried?.placeMillis
        swapTargetMillis = if (input.live) null else place
        carried = carry.copy(placeMillis = swapTargetMillis)
        nativeLanded = false
        metadataSeen = false
        phase = BrowserAirPlayPhase.SwappingNative
    }

    fun nativeError(input: PlaybackInput, carry: AirPlayCarry): AirPlayAction? {
        this.input = input
        if (!active || !swappedFromHls || phase == BrowserAirPlayPhase.ReturningHls || phase == BrowserAirPlayPhase.Idle) return null
        active = false
        val place = lastGoodNativeMillis ?: carried?.placeMillis
        val returnCarry = carry.copy(placeMillis = if (input.live) null else place, paused = nativePaused)
        carried = returnCarry
        phase = BrowserAirPlayPhase.ReturningHls
        engine = BrowserPlaybackEngine.Hls
        returningTargetMillis = if (input.live) null else place
        returningLanded = false
        metadataSeen = false
        swapTargetMillis = null
        lastGoodNativeMillis = place
        return AirPlayAction.ReturnToHls(input, returnCarry, notice = true)
    }

    fun metadata(input: PlaybackInput) {
        this.input = input
        metadataSeen = true
    }

    fun placeToReopen(): Long? = lastGoodNativeMillis ?: carried?.placeMillis

    fun seekDecision(input: PlaybackInput, targetTitleMillis: Long, seekableEndMediaMillis: Long?): AirPlaySeek {
        if (!active || engine != BrowserPlaybackEngine.Native) return AirPlaySeek.Ordinary
        val mediaTarget = input.mediaSeekPosition(targetTitleMillis)
        if (seekableEndMediaMillis != null && mediaTarget >= 0 && mediaTarget <= seekableEndMediaMillis) return AirPlaySeek.Native
        return if (input.remoteSeek != null) AirPlaySeek.Reopen else AirPlaySeek.Native
    }

    fun progress(
        input: PlaybackInput,
        positionMillis: Long,
        durationMillis: Long?,
        readyState: Int,
        seeking: Boolean,
        paused: Boolean,
    ): PlayerFact.Progress? {
        this.input = input
        nativePaused = paused
        val fact = input.mediaProgress(positionMillis, durationMillis)
        when (phase) {
            BrowserAirPlayPhase.SwappingNative -> {
                if (!nativeLanded) {
                    if (!landed(input, fact, readyState, seeking, swapTargetMillis)) return null
                    nativeLanded = true
                    metadataSeen = true
                    if (!input.live) lastGoodNativeMillis = fact.positionMillis
                    phase = BrowserAirPlayPhase.NativeAirPlay
                } else if (!input.live && fact.positionMillis > 0 && !seeking) lastGoodNativeMillis = fact.positionMillis
            }
            BrowserAirPlayPhase.NativeAirPlay -> {
                if (!input.live && fact.positionMillis > 0 && !seeking) lastGoodNativeMillis = fact.positionMillis
            }
            BrowserAirPlayPhase.ReturningHls -> {
                if (!returningLanded) {
                    if (!landed(input, fact, readyState, seeking, returningTargetMillis)) return null
                    returningLanded = true
                    phase = BrowserAirPlayPhase.Idle
                    returningTargetMillis = null
                }
                if (!input.live && fact.positionMillis > 0 && !seeking) lastGoodNativeMillis = fact.positionMillis
            }
            BrowserAirPlayPhase.Idle -> {
                if (engine == BrowserPlaybackEngine.Native && !input.live && fact.positionMillis > 0 && !seeking) lastGoodNativeMillis = fact.positionMillis
            }
        }
        return fact
    }

    private fun landed(input: PlaybackInput, fact: PlayerFact.Progress, readyState: Int, seeking: Boolean, targetMillis: Long?): Boolean {
        if (!metadataSeen || seeking || readyState < 2) return false
        if (input.live || targetMillis == null) return true
        return !missedLanding(targetMillis, fact.positionMillis, fact.durationMillis)
    }
}

internal data class NativeAudioTrack(val index: Int, val language: String?, val name: String?, val enabled: Boolean)
internal data class NativeSubtitleTrack(val index: Int, val language: String?, val label: String?)

internal fun chooseNativeAudioTrack(tracks: List<NativeAudioTrack>, wanted: AirPlayAudio): Int? {
    if (tracks.isEmpty()) return null
    val language = wanted.language?.lowercase()
    val name = wanted.name?.trim()
    return tracks.firstOrNull { language != null && it.language?.lowercase() == language && (name == null || it.name?.trim() == name) }?.index
        ?: tracks.firstOrNull { language != null && it.language?.lowercase() == language }?.index
        ?: tracks.firstOrNull { name != null && it.name?.trim() == name }?.index
        ?: tracks.firstOrNull { it.enabled }?.index
        ?: tracks.first().index
}

internal fun chooseNativeSubtitleTrack(tracks: List<NativeSubtitleTrack>, wanted: AirPlaySubtitle): Int? {
    if (wanted.mode != AirPlaySubtitleMode.Playlist) return null
    val language = wanted.language?.lowercase()
    val name = wanted.name?.trim()
    return tracks.firstOrNull { language != null && it.language?.lowercase() == language }?.index
        ?: tracks.firstOrNull { name != null && it.label?.trim() == name }?.index
        ?: tracks.firstOrNull()?.index
}
