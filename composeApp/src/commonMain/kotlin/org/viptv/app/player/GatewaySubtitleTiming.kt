package org.viptv.app.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val GATEWAY_CAPTION_BYTES = 2 * 1024 * 1024
private val captionHash = Regex("[a-f0-9]{64}")
private val nonDialogue = Regex("""^(?:[♪♫♬].*|\[[^]]+]\s*|\([^)]*\)\s*|(?:opening|ending|theme) (?:song|music)\b.*)$""", RegexOption.IGNORE_CASE)
private val namedDub = Regex("""\b(?:dub(?:bed)?\s*[:=]\s*([a-z]+(?:-[a-z]{2,4})?)|([a-z]+)[ -]+dub(?:bed)?)\b""", RegexOption.IGNORE_CASE)

internal data class GatewaySubtitleAudio(val ordinal: Int, val language: String?, val allowMuxed: Boolean = false) {
    fun matches(tracks: List<PlaybackTrack>): Boolean {
        if (tracks.isEmpty()) return allowMuxed
        val track = tracks.singleOrNull() ?: return false
        val expectedLanguage = languageCode(language)
        val actualLanguage = languageCode(track.language)
        return track.selected && track.id == ordinal &&
            (expectedLanguage == null || actualLanguage == null || expectedLanguage == actualLanguage)
    }
}

internal fun gatewayCaptionEligible(label: String, forced: Boolean, cueText: List<String>, audioLanguage: String? = null): Boolean {
    val audio = languageCode(audioLanguage)
    val declaredDub = namedDub.findAll(label).mapNotNull { match ->
        val declared = match.groups[1]?.value ?: match.groups[2]?.value
        languageCode(declared)?.takeIf { languageName(it) != it }
    }
    return !signsOnlySubtitle(label, forced) && cueText.any { text ->
        text.lineSequence().map(String::trim).any { line -> line.any(Char::isLetter) && !nonDialogue.matches(line) }
    } && declaredDub.all { it == audio }
}

internal data class GatewayCaptionSelection(val id: String, val canonicalVtt: String, val audioKey: String)
internal data class GatewayCaptionAsset(val canonicalVtt: String, val hash: String)
internal data class GatewaySubtitleRecord(
    val generation: String,
    val revision: Long,
    val media: String,
    val audio: String,
    val subtitle: String,
    val manual: Boolean,
    val state: SubtitleSyncAvailability,
    val correction: SubtitleCorrection?,
) {
    fun sameBinding(other: GatewaySubtitleRecord): Boolean =
        generation == other.generation && media == other.media && audio == other.audio && subtitle == other.subtitle
}

internal interface GatewaySubtitleTransport {
    suspend fun attach(id: String): GatewayCaptionAsset
    suspend fun start(id: String): GatewaySubtitleRecord
    suspend fun read(): GatewaySubtitleRecord
    suspend fun stop(generation: String)
}

internal class GatewaySubtitleLease(val audio: GatewaySubtitleAudio, val transport: GatewaySubtitleTransport) {
    val worker = Mutex()
}

internal class GatewaySubtitleTiming(
    scope: CoroutineScope,
    private val session: SubtitleSyncSession,
    private val transport: GatewaySubtitleTransport,
    worker: Mutex = Mutex(),
) {
    private var selected: GatewayCaptionSelection? = null

    init {
        session.configureRoute(SubtitleSyncRoute.BrowserGatewayHls)
        scope.launch {
            session.target.collectLatest { target ->
                val current = selected
                if (target != null && current != null) worker.withLock { checkTiming(current, target) }
            }
        }
    }

    fun select(selection: GatewayCaptionSelection?, audioAvailable: Boolean = selection != null) {
        val replaced = selected != selection && selected != null
        selected = selection
        session.setLocalAudioAvailable(audioAvailable)
        if (replaced) session.discontinuity()
    }

    private suspend fun checkTiming(selection: GatewayCaptionSelection, target: SubtitleAnalysisTarget) {
        var first: GatewaySubtitleRecord? = null
        var startedFor: String? = null
        try {
            val asset = checkNotNull(withTimeoutOrNull(15_000) { transport.attach(selection.id) })
            check(captionHash.matches(asset.hash) && asset.canonicalVtt == selection.canonicalVtt)
            // Wait for the bounded POST even on cancellation so DELETE can target its exact generation.
            val initial = checkNotNull(withContext(NonCancellable) {
                startedFor = asset.hash
                withTimeoutOrNull(12_000) { transport.start(selection.id) }.also { first = it }
            })
            currentCoroutineContext().ensureActive()
            check(initial.subtitle == asset.hash && !initial.manual)
            val finished = withTimeoutOrNull(65_000) { observe(target, initial) }
            if (finished == null) session.analysisFailed(target.epoch)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            session.analysisFailed(target.epoch)
        } finally {
            val hash = startedFor
            if (hash != null) revoke(first, hash)
        }
    }

    private suspend fun revoke(first: GatewaySubtitleRecord?, hash: String) = withContext(NonCancellable) {
        // If the POST committed but its response was lost, the lease lock still protects the attempted record.
        val started = first ?: withTimeoutOrNull(3_000) {
            runCatching { transport.read() }.getOrNull()?.takeIf { it.subtitle == hash && !it.manual }
        }
        if (started != null) withTimeoutOrNull(6_000) { runCatching { transport.stop(started.generation) } }
    }

    private suspend fun observe(target: SubtitleAnalysisTarget, initial: GatewaySubtitleRecord) {
        var record = initial
        var revision = 0L
        var previous: GatewaySubtitleRecord? = null
        while (true) {
            check(record.sameBinding(initial) && !record.manual && record.revision >= revision)
            check(record.revision != revision || record == previous)
            if (record.revision > revision) when {
                record.state == SubtitleSyncAvailability.Unavailable || record.state == SubtitleSyncAvailability.RetainedAudioUnavailable -> {
                    session.analysisFailed(target.epoch, retainedAudioUnavailable = record.state == SubtitleSyncAvailability.RetainedAudioUnavailable)
                    return
                }
                record.state == SubtitleSyncAvailability.Accepted && record.correction?.scale != 1.0 -> {
                    session.offer(target.epoch, record.revision, SubtitleSyncAvailability.Ambiguous)
                    return
                }
                else -> session.offer(target.epoch, record.revision, record.state, record.correction)
            }
            if (record.state != SubtitleSyncAvailability.Observing) return
            previous = record
            revision = record.revision
            delay(2_000)
            record = transport.read()
            currentCoroutineContext().ensureActive()
        }
    }
}
