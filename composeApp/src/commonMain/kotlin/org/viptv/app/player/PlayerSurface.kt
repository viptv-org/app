package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.viptv.app.connection.withSubtitleMode
import org.viptv.engine.wire.SubtitleCandidate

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
    val owner: Any? = null, internal val liveChannelId: String? = null) {
    init { require(requiredAudioIndex == null || requiredAudioIndex >= 0) }
    internal var tvPlaybackAttempt: TvPlaybackAttempt? = null
    internal var selectedAudioLanguage: String? = null
    internal var finishReport = org.viptv.app.state.FinishReport()
    internal var length = MediaLength()
    internal var initialVolume: Float = 1f
    internal var speedPick: SpeedPick? = null
    internal val chosenSpeed: Double get() = if (live) 1.0 else speedPick?.current ?: 1.0
    internal fun viewerChoseSpeed(speed: Double) { if (!live) speedPick?.choose(speed) }
    var positionMillis: Long = positionMillis
        private set
    var preferences: org.viptv.app.connection.ProfilePreferences = preferences
        private set
    internal val subtitleSync = SubtitleSyncSession()
    internal var gatewaySubtitleLease: GatewaySubtitleLease? = null
    internal var gatewayAudioIdentity: GatewayAudioIdentity? = null
    internal var gatewayEmbeddedSubtitleIdentity: GatewayEmbeddedSubtitleIdentity? = null
    internal var timingRelease: PlaybackTimingRelease? = null
    internal var authorizedTimingRelease: String? = null
    internal var providerChoicesComplete = true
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

    internal fun matchesManagedSeek(embedded: EmbeddedReopenIntent): Boolean =
        timingRelease == embedded.release && embedded.release.stableIdentity != null &&
            gatewayAudioIdentity == embedded.inspectedAudio && gatewayEmbeddedSubtitleIdentity == embedded.inspectedSubtitle

    internal fun trackChoicesForReopen(): PlaybackTrackRestore {
        val subtitle = lastTimingTracks.subtitles.firstOrNull { it.selected }
        val audio = timingAudio
        val release = timingRelease
        val provider = if (subtitle?.fromProvider == true && (audio.startsWith("exact:") || audio.startsWith("session:gateway-audio:"))) {
            val candidate = providerSubtitle(subtitle.id)
            val bytes = candidate?.let { loadedProviderContent[it.id] }
            if (release != null && candidate != null && bytes != null)
                ProviderReopenIntent(release, candidate, bytes, audio, subtitleSync.confirmedManualDelay()) else null
        } else if (subtitle == null) restoreProvider else null
        val embedded = if (subtitle == null) restoreEmbedded else {
            val gatewayAudio = selectedGatewayAudio
            val subtitleIdentity = gatewayEmbeddedSubtitleIdentity
            val gatewaySubtitle = subtitleIdentity?.selectedOutputKey(lastTimingTracks.subtitles)
            val audioIdentity = gatewayAudioIdentity
            val manual = subtitleSync.confirmedManualDelay()
            if (!viewerTrackChoicePending && release?.stableIdentity != null && gatewayAudio != null && audioIdentity != null &&
                subtitleIdentity != null && gatewaySubtitle != null && manual != null)
                EmbeddedReopenIntent(release, gatewayAudio, gatewaySubtitle, manual, audioIdentity, subtitleIdentity) else null
        }
        return PlaybackTrackRestore(lastTimingTracks.audio.firstOrNull { it.selected }, subtitle, provider, embedded)
    }

    private class PickedSubtitle(val id: Int?)
    private var wantedAudio: PlaybackTrack? = null
    private var pickedSubtitle: PickedSubtitle? = null
    private var restored: PlaybackTrackRestore? = null

    internal fun trackChoicesForRetry(): PlaybackTrackRestore {
        val now = trackChoicesForReopen().let { it.copy(audio = wantedAudio ?: it.audio) }
        val subtitle = lastTimingTracks.subtitles.firstOrNull { it.selected }
        val undecided = PlaybackTrackRestore(now.audio, subtitle = null, provider = null, subtitlesDecided = false)
        return when {
            pickedSubtitle?.let { it.id != subtitle?.id } == true -> undecided
            now.provider != null -> now
            subtitle?.fromProvider == true -> undecided
            subtitle != null || viewing.shown -> now
            else -> restored?.takeUnless { it.provider != null || it.subtitle?.fromProvider == true }?.copy(audio = now.audio) ?: undecided
        }
    }

    internal fun restoreTrackChoices(choices: PlaybackTrackRestore, keepManagedSubtitle: Boolean = false) {
        restoreAcrossInputs = true
        restored = choices
        wantedAudio = choices.audio
        restoreAudio = choices.audio
        // A managed subtitle index is not a renderer index. Wait for a confirmed output instead of issuing a track command.
        restoreEmbedded = choices.embedded?.takeIf { it.release == timingRelease }
        restoreSubtitle = choices.subtitle?.takeUnless { it.fromProvider || choices.embedded != null }
        restoreSubtitleOff = choices.subtitlesDecided && restoreSubtitle == null && choices.embedded == null
        restoreProvider = choices.provider?.takeIf { it.release == timingRelease }
        suppressAutomaticProvider = keepManagedSubtitle || choices.subtitle?.fromProvider == true || choices.provider != null
    }

    private var restoreProvider: ProviderReopenIntent? = null
    private var restoreEmbedded: EmbeddedReopenIntent? = null
    private var selectedGatewayAudio: String? = null
    private data class VerifiedProvider(val candidate: SubtitleCandidate, val intent: ProviderReopenIntent, val ticket: Long)
    private var providerTicket = 0L
    private var verifiedProvider: VerifiedProvider? = null
    internal var suppressAutomaticProvider = false
        private set
    private val loadedProviderContent = linkedMapOf<String, ByteArray>()

    internal fun cancelSubtitleRestore() {
        restoreEmbedded = null
        restoreProvider = null
        verifiedProvider = null
    }

    private var viewerTrackChoicePending = false
    private var forgetRefusedPick: () -> Unit = {}

    internal fun viewerChoseTrack(kind: PlaybackTrackKind, id: Int?) {
        val tracks = if (kind == PlaybackTrackKind.Audio) lastTimingTracks.audio else lastTimingTracks.subtitles
        if (tracks.firstOrNull { it.selected }?.id != id) viewerTrackChoicePending = true
        if (kind == PlaybackTrackKind.Subtitle) {
            carriedPick = null
            val before = pickedSubtitle
            val forget = subtitlePicks?.choose(subtitlePick(id))
            pickedSubtitle = PickedSubtitle(id)
            forgetRefusedPick = { pickedSubtitle = before; forget?.invoke() }
        } else {
            val before = wantedAudio
            wantedAudio = tracks.firstOrNull { it.id == id }
            forgetRefusedPick = { wantedAudio = before }
        }
        cancelSubtitleRestore()
    }

    internal fun viewerTrackChoiceRefused() {
        viewerTrackChoicePending = false
        forgetRefusedPick()
        forgetRefusedPick = {}
    }

    internal var subtitlePicks: SubtitlePicks? = null
    private val automatic = MutableStateFlow(preferences)
    internal val automaticSubtitles = automatic.asStateFlow()
    private var carriedPick: SubtitlePick.Track? = null
    private var carriedTrack: Int? = null
    internal val findsCarriedSubtitle: Boolean get() = carriedPick != null && automatic.value != preferences

    private fun subtitlePick(id: Int?): SubtitlePick? = if (id == null) SubtitlePick.Off
        else lastTimingTracks.subtitles.firstOrNull { it.id == id }?.asSubtitlePick(providerSubtitle(id))

    internal fun carrySubtitlePick() {
        carriedPick = null
        carriedTrack = null
        automatic.value = preferences
        when (val pick = subtitlePicks?.current) {
            null -> return
            SubtitlePick.Off -> {
                cancelSubtitleRestore()
                restoreSubtitle = null
                restoreSubtitleOff = true
            }
            is SubtitlePick.Track -> {
                if (restoreSubtitle != null || restoreProvider != null || restoreEmbedded != null) return
                restoreSubtitleOff = false
                carriedPick = pick
            }
        }
        automatic.value = preferences.withSubtitleMode("never")
    }

    internal fun followProfileSubtitles() { automatic.value = preferences }

    private fun carriedTrackCommand(tracks: PlaybackTracks): PlayerCommand.SelectTrack? {
        val pick = carriedPick ?: return null
        val finding = discovery.value == ProviderSubtitleDiscovery.Finding
        val best = pick.bestOf(tracks.subtitles + providerTracks(null)) { providerSubtitle(it.id) }
        if (best == null) {
            if (!finding) followProfileSubtitles()
            return null
        }
        if (tracks.subtitles.none { it.id == best.id }) return null
        if (!finding || providerSubtitle(best.id)?.provider_id == pick.provider) carriedPick = null
        if (best.id == carriedTrack) return null
        carriedTrack = best.id
        return PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, best.id)
    }

    private fun restorationCandidates(previous: SubtitleCandidate): List<SubtitleCandidate> {
        val candidates = providerReleaseCandidates(previous, providerSubtitles.value)
        candidates.singleOrNull { it.id == previous.id }?.let { return listOf(it) }
        // Provider APIs can rotate opaque IDs and reuse labels. Compare the bytes of a bounded set.
        return candidates.takeIf { providerChoicesComplete && it.size <= 4 }.orEmpty()
    }

    internal suspend fun restoreProviderCommand(): PlayerCommand.SelectTrack? {
        val restore = restoreProvider ?: return null
        if (timingRevoked || verifiedProvider != null || timingAudio != restore.audio || timingRelease != restore.release) return null
        val candidates = restorationCandidates(restore.candidate)
        if (candidates.isEmpty()) return null
        val match = withTimeoutOrNull(8_000) {
            coroutineScope {
                candidates.map { candidate ->
                    async { candidate.takeIf { hasRestoredContent(it.id, restore.bytes) } }
                }.awaitAll().filterNotNull().singleOrNull()
            }
        }
        if (timingRevoked || restoreProvider !== restore || timingAudio != restore.audio ||
            timingRelease != restore.release || restorationCandidates(restore.candidate).toSet() != candidates.toSet()) return null
        if (match == null) {
            cancelSubtitleRestore()
            return null
        }
        val ticket = ++providerTicket
        verifiedProvider = VerifiedProvider(match, restore, ticket)
        return PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, providerTrackId(match.id), ticket)
    }

    private suspend fun hasRestoredContent(id: String, canonical: ByteArray): Boolean = try {
        subtitleContent?.invoke(id)?.contentEquals(canonical) == true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    internal fun permitsProviderRestore(ticket: Long?, candidateId: String?): Boolean = ticket == null ||
        verifiedProvider?.let {
            !timingRevoked && it.ticket == ticket && it.candidate.id == candidateId &&
                it.intent.audio == timingAudio && it.intent.release == timingRelease && it.candidate in providerSubtitles.value
        } == true

    internal suspend fun loadProviderSubtitle(id: String, restore: Long? = null): ByteArray {
        check(permitsProviderRestore(restore, id))
        val bytes = if (restore != null) requireNotNull(verifiedProvider).intent.bytes.copyOf()
            else requireNotNull(subtitleContent)(id)
        rememberProviderContent(id, bytes)
        return bytes
    }

    internal fun rememberProviderContent(id: String, bytes: ByteArray) {
        if (bytes.isNotEmpty() && bytes.size <= GATEWAY_CAPTION_BYTES) {
            loadedProviderContent.remove(id)
            loadedProviderContent[id] = bytes.copyOf()
            val selected = lastTimingTracks.subtitles.firstOrNull { it.selected }?.let { providerSubtitleId(it.id) }
            if (loadedProviderContent.size > 2)
                loadedProviderContent.remove(loadedProviderContent.keys.first { it != selected })
        }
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
        carriedTrackCommand(tracks)?.let(::add)
    }

    private var timingRevoked = false
    private val providerTimingIdentity = mutableMapOf<String, String>()
    private var timingAudio = "session:unknown"

    internal fun identifyProviderTiming(id: String, digest: String) {
        providerTimingIdentity[id] = "exact:subtitle-content:$digest"
    }

    private fun providerTimingKey(id: String) = providerTimingIdentity[id] ?: "session:provider:$id"

    internal fun reportTimingTracks(tracks: PlaybackTracks, audioScope: String? = null, allowGatewayAudio: Boolean = true) {
        val selectedAudio = tracks.audio.firstOrNull { it.selected }
        val subtitle = tracks.subtitles.firstOrNull { it.selected }
        if (lastTimingTracks.audio.firstOrNull { it.selected } != selectedAudio ||
            lastTimingTracks.subtitles.firstOrNull { it.selected } != subtitle) {
            viewerTrackChoicePending = false
            forgetRefusedPick = {}
        }
        lastTimingTracks = tracks
        if (timingRevoked) return
        val inspected = gatewayAudioIdentity?.takeIf { allowGatewayAudio }?.timingKey(tracks.audio, authorizedTimingRelease.timingReleaseToken() != null)
        selectedGatewayAudio = inspected.takeIf { gatewayAudioIdentity?.verifiedOutput == true }
        timingAudio = inspected ?: audioScope ?: selectedAudio?.timingKey() ?: "session:unknown"
        offsets.scopeAudio(selectedAudio?.timingKey())
        val identity = subtitle?.let { SubtitleSyncIdentity(id, timingAudio, it.timingKey()) }
        subtitleSync.selectTrack(identity, subtitle?.fromProvider == true)
        restoreEmbedded?.let { embedded ->
            if (embedded.release == timingRelease && embedded.audio == selectedGatewayAudio &&
                embedded.subtitle == gatewayEmbeddedSubtitleIdentity?.selectedOutputKey(tracks.subtitles)) {
                restoreEmbedded = null
                subtitleSync.restoreConfirmedManualDelay(embedded.manual)
            }
        }
        val provider = subtitle?.let { providerSubtitleId(it.id) }
        val restored = verifiedProvider?.takeIf { permitsProviderRestore(it.ticket, provider) }?.intent
        if (restored != null) {
            cancelSubtitleRestore()
            restored.manual?.let(subtitleSync::restoreConfirmedManualDelay)
        }
    }

    internal fun providerCueTiming(track: String, cues: List<SubtitleCueInterval>) {
        if (!timingRevoked) subtitleSync.select(SubtitleSyncIdentity(id, timingAudio, providerTimingKey(track)), cues)
    }

    internal fun revokeTiming() {
        timingRevoked = true
        cancelSubtitleRestore()
        subtitleSync.selectTrack(null, providerTrack = false)
        offsets.scopeAudio(null)
    }

    private fun PlaybackTrack.timingKey(): String = if (fromProvider) providerSubtitleId(id)?.let(::providerTimingKey) ?: "session:track:$id"
        else (timingIdentity?.takeIf { stableFileTracks } ?: "session:track:$id")

    internal val stats = stats
    internal var failureDetail: PlaybackErrorDetail? = null
    // Whether its last connection started with the same data as the one that ended, or null for a player that can't tell.
    internal var repeats: Boolean? = null
    internal var lastLivePicture = LastLivePicture()
    internal val place = PlaybackPlace(positionMillis + timelineOffsetMillis)
    internal var viewing = Viewing()
    internal var remoteRestart: ((paused: Boolean) -> Unit)? = null

    internal fun reopenAt(titlePositionMillis: Long?, preferences: org.viptv.app.connection.ProfilePreferences) {
        if (titlePositionMillis != null && !live) {
            positionMillis = mediaSeekPosition(titlePositionMillis)
            place.sought(titlePositionMillis, chosen = true)
        }
        this.preferences = preferences
        viewing = viewing.anew()
        carrySubtitlePick()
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
    data class Presentation(val proof: PresentationProof, val atNanos: Long? = null, val exact: Boolean = false, val statesEnd: Boolean = false) : PlayerFact
    data class Progress(val positionMillis: Long, val durationMillis: Long?) : PlayerFact
    // What the renderer actually holds, in title coordinates. A renderer that cannot tell sends nothing.
    data class Buffered(val ranges: List<BufferedRange>) : PlayerFact
    data class Status(val name: String) : PlayerFact
    // Paused or resumed from outside the app while waiting, which Status cannot tell.
    data class PauseChanged(val paused: Boolean) : PlayerFact
    // The renderer's own share of the buffer it needs before a first frame; a renderer without that measure sends nothing.
    data class Startup(val fraction: Float) : PlayerFact
    // Sent while waiting. fed: the renderer holds enough media to play on; decoded is null where it cannot be counted.
    data class Working(val loaded: Long, val decoded: Long?, val fed: Boolean, val silentMillis: Long = 0) : PlayerFact
    data class Properties(val volume: Float, val speed: Double, val subtitleSize: Float = 1f) : PlayerFact
    data class Tracks(val options: PlaybackTracks) : PlayerFact
    data object Failed : PlayerFact
    // The renderer gave up on the device: it no longer answers or no longer moves. No screen shows this fact by itself.
    data object Stuck : PlayerFact
    data class CutShort(val endMillis: Long) : PlayerFact
    data class ControlFailed(val control: PlaybackControl) : PlayerFact
    // The clock advances with no presented frame: a stream this device cannot decode.
    data object Undecodable : PlayerFact
    // Every sample of the presented picture was identical: the source is probably an error slate, not the title.
    data object ProbableErrorSlate : PlayerFact
}

internal data class PlaybackErrorDetail(val code: String, val status: Int? = null, val detail: String? = null)

internal val PlayerFact.ended: Boolean get() = this is PlayerFact.Status && name == "Ended"

internal fun PlayerFact.endsTitle(input: PlaybackInput?): Boolean = ended && input?.live != true

internal fun PlayerFact.stopsRenderer(input: PlaybackInput?): Boolean =
    (this == PlayerFact.Failed || this == PlayerFact.Undecodable || this is PlayerFact.CutShort) && input?.live != true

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
