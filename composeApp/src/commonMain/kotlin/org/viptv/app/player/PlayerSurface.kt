package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class PlaybackInput(val id: String, val uri: String, val headers: Map<String, String> = emptyMap(), positionMillis: Long = 0, val profileId: String? = null, val revision: Long = 0,
    providerSubtitles: List<org.viptv.engine.wire.SubtitleCandidate> = emptyList(),
    val subtitleContent: (suspend (String) -> ByteArray)? = null,
    val timelineOffsetMillis: Long = 0, val durationMillis: Long? = null,
    val remoteSeek: ((Long) -> Unit)? = null,
    preferences: org.viptv.app.connection.ProfilePreferences = org.viptv.app.connection.ProfilePreferences(), val live: Boolean = false,
    val diagnostics: ((String) -> Unit)? = null, val mimeType: String? = null,
    val requiredAudioIndex: Int? = null,
    val title: String? = null,
    // Loopback media of this device's torrent runtime: reads wait on peers, not a server.
    val localTorrent: Boolean = false,
    val startChosen: Boolean = false,
    offsets: TimingOffsets = TimingOffsets(),
    stats: PlaybackStats = PlaybackStats(),
    val owner: Any? = null) {
    init { require(requiredAudioIndex == null || requiredAudioIndex >= 0) }
    internal var selectedAudioLanguage: String? = null
    internal var finishReport = org.viptv.app.state.FinishReport()
    internal var initialVolume: Float = 1f
    var positionMillis: Long = positionMillis
        private set
    var preferences: org.viptv.app.connection.ProfilePreferences = preferences
        private set
    internal val subtitleSync = SubtitleSyncSession()
    internal var gatewaySubtitleLease: GatewaySubtitleLease? = null
    val offsets = PlaybackOffsets(offsets, subtitleSync)
    internal var stableFileTracks = false
    internal var returnToTrackSettings = false
    internal var returnToEpisodePicker = false
    internal var episodeSwitchConfirmed = false
    internal var returnToSync: org.viptv.app.features.player.SyncKind? = null
    internal var lastTimingTracks = PlaybackTracks()
        private set
    private var restoreAudio: PlaybackTrack? = null
    private var restoreSubtitle: PlaybackTrack? = null
    private var restoreSubtitleOff = false
    private var restoreAcrossInputs = false

    internal fun restoreCurrentTrackChoices() {
        restoreAcrossInputs = false
        restoreAudio = lastTimingTracks.audio.firstOrNull { it.selected }
        restoreSubtitle = lastTimingTracks.subtitles.firstOrNull { it.selected }
        restoreSubtitleOff = restoreSubtitle == null
    }

    internal fun restoreTrackChoicesFrom(previous: PlaybackInput) {
        restoreAcrossInputs = true
        restoreAudio = previous.lastTimingTracks.audio.firstOrNull { it.selected }
        val subtitle = previous.lastTimingTracks.subtitles.firstOrNull { it.selected }
        restoreSubtitle = subtitle?.takeUnless { it.fromProvider }
        restoreSubtitleOff = subtitle == null || subtitle.fromProvider
    }

    internal fun restoredTrackCommands(tracks: PlaybackTracks): List<PlayerCommand.SelectTrack> = buildList {
        fun match(previous: PlaybackTrack?, available: List<PlaybackTrack>): PlaybackTrack? {
            if (previous == null) return null
            if (!restoreAcrossInputs) return available.firstOrNull { it.id == previous.id && it.language == previous.language && it.name == previous.name }
            previous.timingIdentity?.let { key -> available.singleOrNull { it.timingIdentity == key }?.let { return it } }
            return available.singleOrNull { !it.fromProvider && previous.language != null && it.language == previous.language &&
                it.label == previous.label && it.name == previous.name && it.forced == previous.forced }
        }
        match(restoreAudio, tracks.audio)?.let { track ->
            restoreAudio = null
            add(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, track.id))
        }
        match(restoreSubtitle, tracks.subtitles)?.let { track ->
            restoreSubtitle = null
            add(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, track.id))
        }
        if (restoreSubtitleOff) {
            restoreSubtitleOff = false
            add(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, null))
        }
    }

    private var timingRevoked = false
    private val providerTimingIdentity = mutableMapOf<String, String>()
    private var timingAudio = "session:unknown"

    internal fun identifyProviderTiming(id: String, digest: String) {
        providerTimingIdentity[id] = "exact:subtitle-content:$digest"
    }

    private fun providerTimingKey(id: String) = providerTimingIdentity[id] ?: "session:provider:$id"

    internal fun reportTimingTracks(tracks: PlaybackTracks, audioScope: String? = null) {
        lastTimingTracks = tracks
        if (timingRevoked) return
        val selectedAudio = tracks.audio.firstOrNull { it.selected }
        val subtitle = tracks.subtitles.firstOrNull { it.selected }
        timingAudio = audioScope ?: selectedAudio?.timingKey() ?: "session:unknown"
        offsets.scopeAudio(selectedAudio?.timingKey())
        val identity = subtitle?.let { SubtitleSyncIdentity(id, timingAudio, it.timingKey()) }
        subtitleSync.selectTrack(identity, subtitle?.fromProvider == true)
    }

    internal fun providerCueTiming(track: String, cues: List<SubtitleCueInterval>) {
        if (!timingRevoked) subtitleSync.select(SubtitleSyncIdentity(id, timingAudio, providerTimingKey(track)), cues)
    }

    internal fun revokeTiming() {
        timingRevoked = true
        subtitleSync.selectTrack(null, providerTrack = false)
        offsets.scopeAudio(null)
    }

    private fun PlaybackTrack.timingKey(): String = if (fromProvider) providerSubtitleId(id)?.let(::providerTimingKey) ?: "session:track:$id"
        else (timingIdentity?.takeIf { stableFileTracks } ?: "session:track:$id")

    internal val stats = stats
    internal var failureDetail: PlaybackErrorDetail? = null
    internal val place = PlaybackPlace(positionMillis + timelineOffsetMillis)

    internal fun reopenAt(titlePositionMillis: Long?, preferences: org.viptv.app.connection.ProfilePreferences) {
        if (titlePositionMillis != null && !live) {
            positionMillis = mediaSeekPosition(titlePositionMillis)
            place.sought(titlePositionMillis, chosen = true)
        }
        this.preferences = preferences
    }
    private val subtitleChoices = kotlinx.coroutines.flow.MutableStateFlow(providerSubtitles)
    private val subtitleIds = kotlinx.coroutines.flow.MutableStateFlow(providerSubtitles.map { it.id }.distinct())
    val providerSubtitles = subtitleChoices.asStateFlow()
    private val discovery = MutableStateFlow(ProviderSubtitleDiscovery.Ready)
    internal val providerDiscovery = discovery.asStateFlow()
    internal var retryProviderDiscovery: () -> Unit = {}
    internal fun reportProviderDiscovery(state: ProviderSubtitleDiscovery) { discovery.value = state }

    internal fun updateProviderSubtitles(values: List<org.viptv.engine.wire.SubtitleCandidate>) {
        while (true) {
            val previous = subtitleIds.value
            if (subtitleIds.compareAndSet(previous, (previous + values.map { it.id }).distinct())) break
        }
        subtitleChoices.value = values
    }
    internal fun providerTrackId(id: String): Int = Int.MIN_VALUE + subtitleIds.value.indexOf(id).also { require(it >= 0) }
    internal fun providerSubtitleId(track: Int): String? = (track.toLong() - Int.MIN_VALUE.toLong())
        .takeIf { it >= 0 && it < subtitleIds.value.size }?.let { subtitleIds.value[it.toInt()] }
    override fun toString() = "PlaybackInput(id=$id, media=<private>)"
}

internal enum class ProviderSubtitleDiscovery { Finding, Ready, Failed }

sealed interface PlayerFact {
    // Exactness refers to this stated renderer proof, never physical scanout.
    data class Presentation(val proof: PresentationProof, val atNanos: Long? = null, val exact: Boolean = false) : PlayerFact
    data class Progress(val positionMillis: Long, val durationMillis: Long?) : PlayerFact
    // What the renderer actually holds, in title coordinates. A renderer that cannot tell sends nothing.
    data class Buffered(val ranges: List<BufferedRange>) : PlayerFact
    data class Status(val name: String) : PlayerFact
    // The renderer's own share of the buffer it needs before a first frame; a renderer without that measure sends nothing.
    data class Startup(val fraction: Float) : PlayerFact
    // Sent while waiting. fed: the renderer holds enough media to play on; decoded is null where it cannot be counted.
    data class Working(val loaded: Long, val decoded: Long?, val fed: Boolean) : PlayerFact
    data class Properties(val volume: Float, val speed: Double, val subtitleSize: Float = 1f) : PlayerFact
    data class Tracks(val options: PlaybackTracks) : PlayerFact
    data object Failed : PlayerFact
    data class ControlFailed(val control: PlaybackControl) : PlayerFact
    // The clock advances with no presented frame: a stream this device cannot decode.
    data object Undecodable : PlayerFact
    // Every sample of the presented picture was identical: the source is probably an error slate, not the title.
    data object ProbableErrorSlate : PlayerFact
}

internal data class PlaybackErrorDetail(val code: String, val status: Int? = null, val detail: String? = null)

internal fun PlayerFact.stopsRenderer(input: PlaybackInput?): Boolean =
    (this == PlayerFact.Failed || this == PlayerFact.Undecodable) && input?.live != true

// Milliseconds on the title clock; ranges stay separate so a seek that leaves a gap keeps it.
data class BufferedRange(val startMillis: Long, val endMillis: Long)

enum class PresentationProof { BrowserCompositorPresented, AndroidWindowGpuCompleted, AndroidSoftwareDrawCompleted, DesktopDrawCompleted, NativeRendererPresented }

@Composable
expect fun PlayerSurface(input: PlaybackInput, paused: Boolean, fill: Boolean, modifier: Modifier, observe: (PlayerFact) -> Unit, commands: kotlinx.coroutines.flow.Flow<PlayerCommand>)

typealias PlaybackSurface = @Composable (PlaybackInput, Boolean, Boolean, Modifier, (PlayerFact) -> Unit, kotlinx.coroutines.flow.Flow<PlayerCommand>) -> Unit

val DevicePlaybackSurface: PlaybackSurface = { input, paused, fill, modifier, observe, commands ->
    PlayerSurface(input, paused, fill, modifier, observe, commands)
}

internal fun playbackMimeType(format: String?): String? = when (format?.lowercase()) {
    "hls", "m3u8" -> "application/x-mpegURL"
    "dash", "mpd" -> "application/dash+xml"
    else -> null
}
