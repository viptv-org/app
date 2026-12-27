package org.viptv.app.downloads

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlin.concurrent.Volatile
import org.viptv.app.connection.SavedPlace
import org.viptv.app.connection.ServerIdentity
import org.viptv.app.connection.airAtMillis
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.connection.epochMillis
import org.viptv.app.player.standInClip
import org.viptv.app.state.PlaybackProgressState
import org.viptv.app.state.playbackProgressState
import org.viptv.app.state.reachedRewatchThreshold
import org.viptv.app.state.sameTitle
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SubtitleCandidate

enum class DownloadNetwork { None, Metered, Unmetered }

internal interface DownloadFiles {
    fun size(name: String): Long
    fun open(name: String, append: Boolean): DownloadSink
    fun write(name: String, bytes: ByteArray)
    fun read(name: String): ByteArray?
    fun readRange(name: String, offset: Long, count: Int): ByteArray {
        val bytes = read(name) ?: return ByteArray(0)
        if (offset < 0 || offset >= bytes.size || count <= 0) return ByteArray(0)
        val start = offset.toInt()
        return bytes.copyOfRange(start, minOf(bytes.size, start + count))
    }
    fun delete(name: String)
    fun path(name: String): String
    fun freeBytes(): Long
    fun readBook(): String?
    fun writeBook(text: String)
}

internal interface DownloadSink {
    fun write(bytes: ByteArray, count: Int)
    fun close()
}

internal class DownloadResolution(val source: SourceCandidate, val url: String, val headers: Map<String, String>,
    val mimeType: String?, val sizeBytes: Long?, val unfit: List<SourceCandidate> = emptyList())

internal fun interface DownloadResolver {
    fun accepts(profileId: String): Boolean = true
    suspend fun resolve(record: DownloadRecord, settings: DownloadSettings): DownloadResolution
    fun rejected(record: DownloadRecord) {}
}

internal class FetchedSubtitles(val files: List<Pair<SubtitleCandidate, ByteArray>>, val complete: Boolean = true)

internal interface DownloadSubtitleFetcher {
    fun accepts(profileId: String): Boolean
    suspend fun fetch(record: DownloadRecord): FetchedSubtitles
}

internal interface DownloadSegmentFetcher {
    fun accepts(profileId: String): Boolean
    suspend fun fetch(record: DownloadRecord): List<DownloadSegment>
}

internal class ProbedTracks(val tracks: List<DownloadTrack>, val subtitlesListed: Boolean = false)

internal fun interface DownloadProbe {
    suspend fun tracks(path: String): ProbedTracks
    fun durationMillis(path: String): Long? = null
}

internal class DownloadUnavailable(message: String) : Exception(message)

internal const val SOURCE_STOPPED = "The source stopped working."

internal class DownloadDeferred(val retryAfterMillis: Long) : Exception()

private class ExpiredUrl : Exception()
private class OutOfSpace : Exception()
private class TransferFailed(val status: Int) : Exception("The download server answered $status.")
private class NetworkLost : Exception()
private class RestartTransfer : Exception()
private class ContinueTransfer : Exception()
private class DamagedTransfer : Exception()
private class SourceRejected : Exception()

private class RunningTransfer(val id: String, val job: Job, var startsOver: Boolean = false)

private data class AnswerContext(val network: DownloadNetwork, val validated: Boolean)

private data class ContentRange(val start: Long, val end: Long, val total: Long?)

private val CONTENT_RANGE = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

private fun parseContentRange(value: String): ContentRange? {
    val match = CONTENT_RANGE.matchEntire(value.trim()) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].let { if (it == "*") null else it.toLongOrNull() ?: return null }
    if (end < start || (total != null && total <= end)) return null
    return ContentRange(start, end, total)
}

internal class DownloadRequest(val profileId: String, val card: Card, val seriesTitle: String?, val smart: Boolean = false,
    val source: SourceCandidate? = null, val release: SourceCandidate? = null)

internal class DownloadEngine(
    private val files: DownloadFiles,
    private val client: HttpClient,
    val network: StateFlow<DownloadNetwork>,
    private val scope: CoroutineScope,
    private val clock: () -> Long = ::epochMillis,
    private val retryDelays: List<Long> = listOf(2_000L, 10_000L, 30_000L),
    private val sweepMillis: Long = 60_000L,
    private val saveDelayMillis: Long = 1_000L,
    private val settleMillis: Long = 20_000L,
    private val probe: DownloadProbe? = null,
    val validated: StateFlow<Boolean> = MutableStateFlow(true),
    private val subtitlePauses: List<Long> = listOf(5_000L, 15_000L, 30_000L),
    private var hosted: Boolean = true,
    private val mobileWaitMillis: Long = 5_000L,
) : Downloads {
    private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val lock = SynchronizedObject()
    private val publishing = SynchronizedObject()
    private val saving = SynchronizedObject()
    private var book = load()
    private val itemFlow = MutableStateFlow(emptyList<DownloadItem>())
    private val storageFlow = MutableStateFlow(DownloadStorage(0, 0))
    private val settingsFlow = MutableStateFlow(book.settings.settings())
    private val evictionFlow = MutableStateFlow(0)
    private val overviewFlow = MutableStateFlow(DownloadOverview())
    private val transferFlow = MutableStateFlow(DownloadTransfers())
    private val demandFlow = MutableStateFlow(DownloadDemand())
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val saves = Channel<Unit>(Channel.CONFLATED)
    private var running: RunningTransfer? = null
    private var resolverValue: DownloadResolver? = null
    private var subtitleFetcherValue: DownloadSubtitleFetcher? = null
    private val fetchingSubtitles = mutableSetOf<String>()
    private val lateSubtitles = Mutex()
    private var segmentFetcherValue: DownloadSegmentFetcher? = null
    private val fetchingSegments = mutableSetOf<String>()
    private val probing = mutableSetOf<String>()
    private val answered = MutableStateFlow(false)
    val serverAnswered: StateFlow<Boolean> = answered.asStateFlow()
    @Volatile private var answeredIn: AnswerContext? = null
    private val answerChanges = MutableStateFlow(0L)
    // A collector of serverAnswered can miss a quick false-then-true flip; this count never repeats.
    val serverAnswerChanges: StateFlow<Long> = answerChanges.asStateFlow()
    val online: Boolean get() = answered.value || (network.value != DownloadNetwork.None && validated.value)

    override val items: StateFlow<List<DownloadItem>> = itemFlow.asStateFlow()
    override val overview: StateFlow<DownloadOverview> = overviewFlow.asStateFlow()
    override val storage: StateFlow<DownloadStorage> = storageFlow.asStateFlow()
    override val settings: StateFlow<DownloadSettings> = settingsFlow.asStateFlow()
    override val evictionNotice: StateFlow<Int> = evictionFlow.asStateFlow()
    val demand: StateFlow<DownloadDemand> = demandFlow.asStateFlow()
    val transfers: StateFlow<DownloadTransfers> = transferFlow.asStateFlow()

    var resolver: DownloadResolver?
        get() = resolverValue
        set(value) { resolverValue = value; requeueWaiting(); announce(); wake.trySend(Unit) }

    var subtitleFetcher: DownloadSubtitleFetcher?
        get() = subtitleFetcherValue
        set(value) { subtitleFetcherValue = value; fetchPendingSubtitles() }

    var segmentFetcher: DownloadSegmentFetcher?
        get() = segmentFetcherValue
        set(value) { segmentFetcherValue = value; fetchPendingSegments() }

    var languages: (profileId: String) -> DownloadLanguages? = { null }
        set(value) { field = value; checkPending() }

    var viewer: (() -> String?)? = null
        set(value) { field = value; publish() }

    var playingId: String? = null
        private set

    init {
        publish()
        var connectivity = network.value to online
        scope.launch {
            combine(network, validated, answered) { kind, _, _ -> kind to online }.collect { now ->
                if (now == connectivity) return@collect
                connectivity = now
                requeueWaiting(); announce(); wake.trySend(Unit); fetchPendingSubtitles(); fetchPendingSegments()
            }
        }
        scope.launch {
            network.collectLatest {
                leaveMobileData(startOver = false)
                delay(mobileWaitMillis)
                leaveMobileData(startOver = true)
            }
        }
        scope.launch { while (true) { saves.receive(); save(); delay(saveDelayMillis) } }
        scope.launch { while (true) { sweep(); delay(sweepMillis) } }
        scope.launch { work() }
        probePending()
        eraseDiscarded()
    }

    fun open(server: ServerIdentity, profiles: Map<String, DownloadOwner> = emptyMap()) {
        var stopped: Job? = null
        var changed = false
        mutate(erased = { changed = true; stopped?.cancel() }) { current ->
            current.opened(server, clock()).knowing(profiles).also { next -> stopped = running?.takeUnless { active -> next.records.any { it.id == active.id } }?.job }
        }
        if (!changed) return
        requeueWaiting()
        sweep()
        wakeUp()
        probePending()
        fetchPendingSegments()
    }

    fun know(profiles: Map<String, DownloadOwner>) = mutate { it.knowing(profiles) }

    fun serves(server: ServerIdentity): Boolean = synchronized(lock) { book.server }?.sameServer(server) != false

    fun onDevice(): Boolean = synchronized(lock) { book.server?.sameServer(ServerIdentity.Device) == true }

    private fun probePending() = all().filter { it.state == DownloadState.Completed && !it.probed }.forEach { probeTracks(it) }

    fun host(available: Boolean) {
        val stopped = synchronized(lock) { hosted = available; running?.job?.takeIf { !available } }
        stopped?.cancel()
        if (!available) { park(); save() }
        wake.trySend(Unit)
    }

    fun probeIfMissing(id: String) {
        record(id)?.takeIf { it.state == DownloadState.Completed && !it.probed }?.let(::probeTracks)
    }

    fun wakeUp() { wake.trySend(Unit); fetchPendingSubtitles(); checkPending() }

    fun viewerChanged() = publish()

    fun checkPending() = permitted().filter { it.unchecked && it.state == DownloadState.Completed }.forEach { checkLanguage(it.id) }

    fun serverReachable(reachable: Boolean) {
        if (reachable) answeredIn = AnswerContext(network.value, validated.value)
        if (answered.compareAndSet(!reachable, reachable)) {
            if (!reachable) answeredIn = null
            answerChanges.update { it + 1 }
        }
    }

    internal fun answerGivenIn(network: DownloadNetwork, validated: Boolean): Boolean =
        answered.value && answeredIn == AnswerContext(network, validated)

    fun holdsDownloads(profileId: String): Boolean = permitted().any { it.replaces == null && it.profileId == profileId }

    fun records(): List<DownloadRecord> = synchronized(lock) { book }.let { now -> now.records.filter { it.replaces == null && now.lists(it) } }

    private fun all(): List<DownloadRecord> = synchronized(lock) { book.records }

    private fun permitted(): List<DownloadRecord> = synchronized(lock) { book }.let { it.records.filter(it::allows) }

    fun record(id: String): DownloadRecord? = held(id)?.takeIf { it.id == playingId || listed(it) }

    fun recordOf(profileId: String, card: Card): DownloadRecord? = cardLookupKey(card).let { key ->
        all().filter { it.replaces == null && it.profileId == profileId && cardLookupKey(it.card) == key && (it.id == playingId || listed(it)) }
            .minByOrNull { it.state != DownloadState.Completed }
    }

    private fun held(id: String): DownloadRecord? = all().firstOrNull { it.id == id }

    private fun listed(record: DownloadRecord): Boolean = synchronized(lock) { book }.lists(record)

    private fun DownloadBook.lists(record: DownloadRecord): Boolean = allows(record) && viewer.let { it == null || it() == record.profileId }

    private fun DownloadBook.seesEveryone(): Boolean = viewer.let { it == null || it()?.let { profile -> adult(profile) } == true }

    private fun allows(record: DownloadRecord): Boolean = synchronized(lock) { book }.allows(record)

    fun withheld(id: String): Boolean = held(id)?.let { !allows(it) } == true

    fun undecided(profileId: String, policy: String): List<DownloadRecord> =
        all().filter { it.replaces == null && it.profileId == profileId && it.verdict?.policy != policy }

    fun limitsKnown(profileId: String, policy: String): Boolean =
        synchronized(lock) { profileId in book.limited } && undecided(profileId, policy).isEmpty()

    fun decide(policy: String, verdicts: Map<String, Boolean>) = changeLimits { current ->
        current.copy(records = current.records.map { record ->
            verdicts[record.id]?.let { record.copy(verdict = DownloadVerdict(policy, it)) } ?: record
        })
    }

    fun askAgain(id: String) {
        change(id) { record -> record.copy(verdict = record.verdict?.copy(policy = "")) }
    }

    fun limit(profileId: String, policy: String) = changeLimits { it.copy(limited = it.limited + (profileId to policy)) }

    fun liftLimits(profileId: String) = changeLimits { current ->
        current.copy(limited = current.limited - profileId,
            records = current.records.map { if (it.profileId == profileId) it.copy(verdict = null) else it })
    }

    private fun changeLimits(transform: (DownloadBook) -> DownloadBook) {
        val now = clock()
        var stopped: Job? = null
        var changed = false
        mutate(erased = { changed = true; stopped?.cancel() }) { current ->
            val next = transform(current)
            val before = current.records.associateBy { it.id }
            stopped = running?.takeIf { active -> next.records.any { it.id == active.id && !next.allows(it) } }?.job
            next.copy(records = next.records.map { record ->
                when {
                    !next.allows(record) -> if (record.state in RUNNING) record.copy(state = DownloadState.Queued) else record
                    before[record.id]?.let(current::allows) == false -> record.copy(watchedAtMillis = record.watchedAtMillis?.let { now })
                    else -> record
                }
            })
        }
        if (changed) { wakeUp(); fetchPendingSegments() }
    }

    fun enqueue(requests: List<DownloadRequest>): List<String> {
        val now = clock()
        val titles = requests.map { downloadId(it.profileId, it.card) }
        var ids = titles
        mutate { current ->
            val known = current.records.filter { it.replaces == null }.associateBy { downloadId(it.profileId, it.card) }
            ids = titles.map { known[it]?.id ?: current.unusedId(it) }
            val added = requests.mapIndexedNotNull { index, request ->
                val id = ids[index]
                val prior = known[titles[index]]
                if (prior != null && prior.state != DownloadState.Failed) null
                else DownloadRecord(id, request.profileId, request.card, request.seriesTitle, addedAtMillis = now + index, smart = request.smart,
                    source = request.source, pinned = request.source != null, release = request.release ?: request.source,
                    verdict = prior?.verdict ?: current.limited[request.profileId]?.let { DownloadVerdict(it, allowed = true) })
            }
            val replaced = added.map { it.id }.toSet()
            current.copy(records = current.records.filter { it.id !in replaced } + added)
        }
        wake.trySend(Unit)
        return ids
    }

    override fun updateSettings(settings: DownloadSettings) {
        mutate { it.copy(settings = settings.record(), pendingNext = if (settings.keepNextEpisodes <= 0) emptyList() else it.pendingNext) }
        leaveMobileData(startOver = true)
        requeueWaiting()
        sweep()
        wake.trySend(Unit)
        fetchPendingSubtitles()
        checkPending()
    }

    fun pendingNext(): List<PendingNext> = synchronized(lock) { book.pendingNext }

    fun rememberPendingNext(entry: PendingNext) = mutate { current ->
        current.copy(pendingNext = current.pendingNext.filterNot { it.matches(entry.profileId, entry.series) } + entry)
    }

    fun forgetPendingNext(profileId: String, series: Card): PendingNext? {
        var removed: PendingNext? = null
        mutate { current ->
            val gone = current.pendingNext.filter { it.matches(profileId, series) }
            if (gone.isEmpty()) current
            else {
                removed = gone.firstOrNull()
                current.copy(pendingNext = current.pendingNext - gone.toSet())
            }
        }
        return removed
    }

    fun forgetAllPendingNext() = mutate { current ->
        if (current.pendingNext.isEmpty()) current else current.copy(pendingNext = emptyList())
    }

    fun replaceSource(id: String, source: SourceCandidate): Boolean {
        val current = record(id) ?: return false
        val same = current.state != DownloadState.Failed && current.source != null && sameRelease(current.source, listOf(source)) != null
        if (same && !current.incomplete) return false
        return fetchInstead(id, source, again = same)
    }

    override fun downloadAgain(id: String) {
        record(id)?.takeIf { it.state == DownloadState.Completed }?.let { fetchInstead(id, it.source, again = true) }
    }

    private fun fetchInstead(id: String, source: SourceCandidate?, again: Boolean): Boolean {
        remove(all().filter { it.replaces == id }.map { it.id }.toSet())
        var dropped: DownloadRecord? = null
        interrupt(id, erased = {
            dropped?.let { unfinished ->
                files.delete(unfinished.fileName)
                unfinished.subtitles.forEach { files.delete(it.fileName) }
            }
        }) { record ->
            dropped = record.takeIf { it.state != DownloadState.Completed }
            val kept = (record.previous ?: record.takeIf { it.state == DownloadState.Completed }?.let {
                DownloadPrevious(it.revision, it.source, it.mimeType, it.bytesDone, it.subtitles, it.tracks, it.subtitlesFetched,
                    it.probeVersion, it.subtitlesListed, it.subtitlesUnanswered, it.endsAtMillis)
            })?.copy(again = again)
            record.copy(revision = maxOf(record.revision, kept?.revision ?: 0) + 1, previous = kept, source = source, pinned = source != null,
                release = source ?: record.release, rejected = if (source == null) emptyList() else record.rejected,
                url = null, headers = emptyMap(), mimeType = null, state = DownloadState.Queued, bytesDone = 0,
                bytesTotal = null, serverTotal = null, failure = null, retryAtMillis = null, smartRetries = 0, subtitles = emptyList(), tracks = emptyList(), subtitlesFetched = false,
                subtitlesUnanswered = false, probeVersion = 0, subtitlesListed = false, endsAtMillis = null)
        } ?: return false
        wake.trySend(Unit)
        return true
    }

    override fun pause(id: String) {
        if (held(id)?.let(::listed) != true) return
        interrupt(id) { if (it.state.active) it.copy(state = DownloadState.Paused) else it }
    }

    override fun resume(id: String) {
        if (held(id)?.let(::listed) != true) return
        change(id) {
            if (it.state == DownloadState.Paused || it.state == DownloadState.Failed || it.state == DownloadState.WaitingForSpace)
                it.copy(state = DownloadState.Queued, failure = null, rejected = if (it.state == DownloadState.Failed) emptyList() else it.rejected) else it
        }
        wake.trySend(Unit)
    }

    override fun cancel(id: String) = delete(id)

    override fun delete(id: String) {
        val record = held(id) ?: return
        if (!synchronized(lock) { book }.deletable(record) || !remove(setOf(id))) return
        requeueWaiting()
        wake.trySend(Unit)
    }

    private fun DownloadBook.deletable(record: DownloadRecord): Boolean = lists(record) || seesEveryone()

    override fun deleteAll() = discard { current ->
        val gone = current.records.filter { it.replaces == null && current.deletable(it) }
        val ids = gone.mapTo(mutableSetOf()) { it.id }
        current.copy(records = current.records.filterNot { it.id in ids || it.replaces in ids },
            pendingNext = current.pendingNext.filterNot { next -> gone.any { next.matches(it.profileId, it.card) } })
    }

    override fun deleteOtherServers() = discard { current ->
        if (!current.seesEveryone()) current
        else current.copy(parked = current.parked.map { it.copy(records = emptyList(), pendingNext = emptyList()) }.filterNot { it.empty })
    }

    private fun discard(transform: (DownloadBook) -> DownloadBook) {
        var stopped: Job? = null
        mutate(erased = { stopped?.cancel() }) { current ->
            val next = transform(current)
            stopped = running?.takeUnless { active -> next.records.any { it.id == active.id } }?.job
            next.copy(discarded = (current.discarded + (current.everyRecord - next.everyRecord.toSet()).flatMap { it.fileNames }).distinct())
        }
        eraseDiscarded()
        requeueWaiting()
        wake.trySend(Unit)
    }

    private fun eraseDiscarded() {
        val names = synchronized(lock) { book.discarded }
        if (names.isEmpty()) return
        scope.launch {
            names.filterNot(::named).forEach(files::delete)
            mutate { it.copy(discarded = it.discarded - names.toSet()) }
        }
    }

    private fun named(file: String): Boolean = synchronized(lock) { book }.everyRecord.any { file in it.fileNames }

    override fun keep(id: String, keep: Boolean) {
        if (held(id)?.let(::listed) != true) return
        change(id) { it.copy(keep = keep) }
        if (!keep) sweep()
    }

    override fun dismissEvictionNotice() = mutate {
        if (it.seesEveryone()) it.copy(evicted = 0, evictions = emptyMap()) else it.copy(evictions = it.evictions - viewer?.invoke().orEmpty())
    }

    override fun localFile(id: String): String? =
        held(id)?.takeIf { it.state == DownloadState.Completed && listed(it) }?.let { files.path(it.fileName) }

    fun subtitleBytes(id: String, subtitleId: String): ByteArray? =
        record(id)?.subtitles?.firstOrNull { it.id == subtitleId }?.let { files.read(it.fileName) }

    fun storeSubtitle(id: String, subtitle: SubtitleCandidate, content: ByteArray): Boolean {
        val record = held(id) ?: return false
        val name = downloadFileName("${record.fileName}|subtitle|${subtitle.id}").removeSuffix(".media") + ".sub"
        try {
            files.write(name, content)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        }
        change(record.id) { current ->
            current.copy(subtitles = current.subtitles.filter { it.id != subtitle.id } +
                DownloadSubtitle(subtitle.id, subtitle.provider_id, subtitle.language, subtitle.label, name))
        }
        return true
    }

    fun storeSegments(id: String, segments: List<DownloadSegment>) {
        change(id) { it.copy(segments = segments) }
    }

    fun cutAt(id: String, endMillis: Long) = change(id) { it.copy(endsAtMillis = endMillis) }

    fun playing(id: String?) {
        playingId = id
        if (id != null) change(id) { it.copy(lastPlayedAtMillis = clock()) }
        else { checkPending(); sweep() }
    }

    fun played(id: String, positionMillis: Long, durationMillis: Long?, watched: Boolean, atMillis: Long = clock()) {
        change(id) { record ->
            val finished = playbackProgressState(positionMillis, durationMillis, ended = watched) is PlaybackProgressState.Finished
            val staysFinished = !finished && record.watchedAtMillis != null && !reachedRewatchThreshold(positionMillis, durationMillis)
            record.copy(
                positionMillis = when {
                    staysFinished -> record.positionMillis
                    finished && durationMillis != null -> durationMillis
                    else -> positionMillis
                },
                positionAtMillis = atMillis,
                durationMillis = durationMillis,
                lastPlayedAtMillis = clock(),
                watchedAtMillis = if (finished || staysFinished) record.watchedAtMillis ?: clock() else null,
            )
        }
    }

    fun adoptPlace(id: String, place: SavedPlace, askedAtMillis: Long) = change(id) { record ->
        if (record.positionAtMillis > askedAtMillis || record.outlasts(place)) record
        else record.copy(positionMillis = place.positionMillis, positionAtMillis = minOf(place.savedAtMillis ?: askedAtMillis, askedAtMillis),
            watchedAtMillis = record.watchedAtMillis.takeIf { place.positionMillis == 0L })
    }

    fun queueProgress(progress: OfflineProgress) = mutate { current ->
        val (queued, others) = current.progress.partition { it.sameTitle(progress.profileId, progress.card.identity) }
        current.copy(progress = others + queuedProgress(queued + progress))
    }

    fun supersedeProgress(profileId: String, identity: MediaIdentity, atMillis: Long, finished: Boolean) = mutate { current ->
        current.copy(progress = current.progress.filterNot { it.sameTitle(profileId, identity) && it.atMillis <= atMillis && (finished || !it.finishes) })
    }

    fun markUnfinished(profileId: String, card: Card, positionMillis: Long) = mutate { current ->
        current.copy(
            records = current.records.map {
                if (it.profileId == profileId && sameTitle(it.card, card)) it.copy(watchedAtMillis = null, positionMillis = positionMillis, positionAtMillis = clock()) else it
            },
            progress = current.progress.filterNot { it.profileId == profileId && sameTitle(it.card, card) },
        )
    }

    private fun OfflineProgress.sameTitle(profileId: String, identity: MediaIdentity) = this.profileId == profileId && card.identity == identity

    fun pendingProgress(): List<OfflineProgress> = synchronized(lock) { book.progress }

    fun pendingProgress(profileId: String, identity: MediaIdentity): List<OfflineProgress> =
        pendingProgress().filter { it.sameTitle(profileId, identity) }

    fun settleProgress(sent: OfflineProgress) = mutate { current -> current.copy(progress = current.progress.filterNot { it == sent }) }

    fun sweep() {
        val now = clock()
        val gone = synchronized(lock) { expired(book.records.filter(book::allows), book.settings.settings(), now, playingId) }
        if (gone.isEmpty()) return
        remove(gone.map { it.id }.toSet())
        requeueWaiting()
        wake.trySend(Unit)
    }

    private suspend fun work() {
        while (true) {
            val next = pick()
            announce()
            if (next == null) {
                val retryAt = all().filter { it.state == DownloadState.Queued && resolvable(it) }.mapNotNull { it.retryAtMillis }.minOrNull()
                if (retryAt == null) awaitWake()
                else withTimeoutOrNull((retryAt - clock()).coerceAtLeast(1)) { awaitWake() }
                continue
            }
            val start = next.copy(state = if (next.url == null) DownloadState.Resolving else DownloadState.Downloading, bytesDone = files.size(next.fileName))
            val job = scope.launch(start = CoroutineStart.LAZY) { run(start) }
            if (!claim(next, start, job)) {
                job.cancel()
                if (!synchronized(lock) { hosted }) wake.receive()
                continue
            }
            job.start()
            job.join()
            synchronized(lock) { running = null }
            matchFile(start)
        }
    }

    private suspend fun awaitWake() = coroutineScope {
        // The collector in init misses a network that is lost and back before it runs.
        val back = if (all().none { it.state == DownloadState.WaitingForNetwork }) null else launch {
            combine(network, validated, answered) { _, _, _ -> allowed(settingsFlow.value) }.first { it }
            requeueWaiting()
            wake.trySend(Unit)
        }
        wake.receive()
        back?.cancel()
    }

    private fun claim(next: DownloadRecord, start: DownloadRecord, job: Job): Boolean {
        var claimed = false
        change(next.id) { current ->
            val ready = hosted && current == next && book.allows(current)
            claimed = ready && allowed(book.settings.settings())
            when {
                claimed -> start.also { running = RunningTransfer(next.id, job) }
                ready -> current.copy(state = DownloadState.WaitingForNetwork)
                else -> current
            }
        }
        return claimed
    }

    private fun matchFile(ended: DownloadRecord) {
        val name = ended.fileName
        if (!named(name)) files.delete(name)
        else mutate { current -> current.changingEvery { if (it.id == ended.id && it.fileName == name) it.copy(bytesDone = files.size(name)) else it } }
    }

    private fun announce() = synchronized(publishing) { demandFlow.value = demanded() }

    private fun demanded(): DownloadDemand {
        val (current, active) = synchronized(lock) { book to running?.id }
        val records = current.records
        val settings = settingsFlow.value
        fun demand(phase: DownloadPhase, wanted: List<DownloadRecord>, dueAt: Long? = null) = DownloadDemand(phase,
            wanted.any { record -> !(records.firstOrNull { it.id == record.replaces } ?: record).smart }, settings.wifiOnly, dueAt)
        val pending = records.filter { it.state in PENDING && current.allows(it) || it.id == active }
        if (pending.isEmpty()) return DownloadDemand(wifiOnly = settings.wifiOnly)
        val kind = network.value
        if (!allowed(settings, kind)) return demand(
            if (kind != DownloadNetwork.None && suits(settings, kind)) DownloadPhase.WaitingForInternet else DownloadPhase.WaitingForNetwork, pending)
        val possible = pending.filter { it.id == active || resolvable(it) }
        val now = clock()
        val ready = possible.filter { it.id == active || it.due(now) }
        if (ready.isNotEmpty()) return demand(DownloadPhase.Ready, ready)
        val dueAt = possible.mapNotNull { it.retryAtMillis }.minOrNull() ?: return DownloadDemand(wifiOnly = settings.wifiOnly)
        return demand(DownloadPhase.Later, possible, dueAt)
    }

    private fun DownloadRecord.due(now: Long): Boolean = (retryAtMillis ?: 0) <= now

    private fun resolvable(record: DownloadRecord): Boolean =
        allows(record) && (record.url != null || resolverValue?.accepts(record.profileId) == true)

    private fun park() {
        val state = if (allowed(settingsFlow.value)) DownloadState.Queued else DownloadState.WaitingForNetwork
        mutate { current ->
            current.copy(records = current.records.map {
                if (it.state == DownloadState.Resolving || it.state == DownloadState.Downloading) it.copy(state = state) else it
            })
        }
    }

    private fun allowed(settings: DownloadSettings, kind: DownloadNetwork = network.value): Boolean = online && suits(settings, kind)

    private fun suits(settings: DownloadSettings, kind: DownloadNetwork): Boolean = when (kind) {
        DownloadNetwork.None, DownloadNetwork.Metered -> !settings.wifiOnly
        DownloadNetwork.Unmetered -> true
    }

    private fun onMobileData(): Boolean = network.value == DownloadNetwork.Metered && settingsFlow.value.wifiOnly

    private fun leaveMobileData(startOver: Boolean) {
        val id = synchronized(lock) { running?.id } ?: return
        interrupt(id) {
            if (it.state in RUNNING && onMobileData() && (startOver || running?.startsOver != true)) it.copy(state = DownloadState.WaitingForNetwork) else it
        }
    }

    private suspend fun awaitNoMobileData() {
        if (onMobileData()) combine(network, settingsFlow) { _, _ -> onMobileData() }.first { !it }
    }

    private fun pick(): DownloadRecord? {
        val pending = permitted().filter { it.state in PENDING }.sortedBy { it.addedAtMillis }
        if (pending.isEmpty()) return null
        if (!allowed(settingsFlow.value)) {
            pending.forEach { record -> change(record.id) { if (it.state in PENDING) it.copy(state = DownloadState.WaitingForNetwork) else it } }
            return null
        }
        val now = clock()
        return pending.firstOrNull { it.due(now) && resolvable(it) }
    }

    private suspend fun run(start: DownloadRecord) {
        var record = start
        var attempt = 0
        var expirations = 0
        while (true) {
            try {
                requireNetwork()
                if (record.url == null) record = resolve(record).also { requireNetwork() }
                ensureSpace(record)
                record = transfer(record)
                settle(record.id)
                return
            } catch (error: CancellationException) { throw error }
            catch (error: DownloadUnavailable) {
                if (retrySmartSource(record, error)) return
                fail(record.id, error.message); return
            }
            catch (error: DownloadDeferred) {
                update(record.id) { it.copy(state = DownloadState.Queued, retryAtMillis = clock() + error.retryAfterMillis) }
                return
            }
            catch (_: NetworkLost) {
                update(record.id) { it.copy(state = DownloadState.WaitingForNetwork) }
                return
            }
            catch (_: OutOfSpace) {
                if (record.replaces != null) { remove(setOf(record.id)); return }
                val waiting = update(record.id) { it.copy(state = DownloadState.WaitingForSpace) }
                if (spacePlan(waiting) != null) change(record.id) { if (it.state == DownloadState.WaitingForSpace) it.copy(state = DownloadState.Queued) else it }
                return
            }
            catch (_: ExpiredUrl) {
                record = update(record.id) { it.copy(url = null, headers = emptyMap()) }
                if (++expirations > 2) { fail(record.id, "The source link kept expiring. Try again later."); return }
                if (resolverValue?.accepts(record.profileId) != true) { update(record.id) { it.copy(state = DownloadState.Queued) }; return }
            }
            catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                record = update(record.id) { it }
                if (!allowed(settingsFlow.value)) {
                    update(record.id) { it.copy(state = DownloadState.WaitingForNetwork) }
                    return
                }
                if (attempt >= retryDelays.size) {
                    fail(record.id, (error as? TransferFailed)?.message ?: "The download stopped. Try again.")
                    return
                }
                delay(retryDelays[attempt++])
            }
        }
    }

    private fun retrySmartSource(record: DownloadRecord, error: DownloadUnavailable): Boolean {
        if (!record.smart || record.replaces != null || record.url != null) return false
        if (record.pinned && error.message in DOWNLOAD_BLOCKS) return false
        val airAt = record.card.airAtMillis() ?: return false
        val now = clock()
        val age = now - airAt
        if (age < 0 || age >= SMART_SOURCE_WAIT_MILLIS) return false
        val delay = when (record.smartRetries) {
            0 -> SMART_FIRST_RETRY_MILLIS
            1 -> SMART_SECOND_RETRY_MILLIS
            else -> SMART_LATER_RETRY_MILLIS
        }
        update(record.id) {
            it.copy(state = DownloadState.Queued, failure = null, retryAtMillis = now + delay, smartRetries = it.smartRetries + 1)
        }
        return true
    }

    suspend fun remoteTracks(source: DownloadResolution): List<DownloadTrack>? = remoteTracks(client, source.url, source.headers)

    private suspend fun resolve(record: DownloadRecord): DownloadRecord {
        val resolver = resolverValue?.takeIf { it.accepts(record.profileId) } ?: throw ExpiredUrl()
        update(record.id) { it.copy(state = DownloadState.Resolving, failure = null, retryAtMillis = null) }
        val resolution = resolver.resolve(record, settingsFlow.value)
        val sameRelease = record.source != null && sameRelease(record.source, listOf(resolution.source)) != null
        val keepBytes = record.bytesDone > 0 && sameRelease
        val total = resolution.sizeBytes ?: resolution.source.presentation?.size_bytes ?: record.bytesTotal.takeIf { keepBytes }
        return update(record.id, erased = { if (!keepBytes) files.delete(record.fileName) }) {
            it.copy(state = DownloadState.Downloading, source = resolution.source, url = resolution.url, headers = resolution.headers,
                mimeType = resolution.mimeType, bytesTotal = total, bytesDone = if (keepBytes) it.bytesDone else 0,
                serverTotal = it.serverTotal.takeIf { keepBytes }, unfit = (it.unfit + resolution.unfit).distinct())
        }
    }

    private fun requireNetwork() { if (!allowed(settingsFlow.value)) throw NetworkLost() }

    private fun ensureSpace(record: DownloadRecord, grown: Boolean = false) {
        if (record.replaces != null && maxOf(record.bytesTotal ?: 0, record.bytesDone) > MAX_REPLACEMENT_BYTES - record.replacementBytes)
            throw DownloadUnavailable("The replacement is too large.")
        val plan = spacePlan(record, grown) ?: throw OutOfSpace()
        if (plan.isEmpty()) return
        if (record.replaces != null) throw OutOfSpace()
        remove(plan.map { it.id }.toSet(), evicted = true)
    }

    private fun spacePlan(record: DownloadRecord, grown: Boolean = false): List<DownloadRecord>? {
        val records = all()
        val used = synchronized(lock) { book }.everyRecord.sumOf { it.storedBytes }
        val limit = effectiveLimit(settingsFlow.value, used, files.freeBytes())
        val needed = if (grown) 0 else ((record.bytesTotal ?: 0) - record.bytesDone).coerceAtLeast(0)
        val withheld = records.filterNot(::allows).map { it.id }
        return evictionPlan(records, protectedIds(records, playingId) + record.id + withheld, needed, limit)
    }

    private suspend fun transfer(start: DownloadRecord): DownloadRecord {
        var record = update(start.id) { it.copy(state = DownloadState.Downloading, bytesDone = start.bytesDone) }
        val url = requireNotNull(record.url)
        var restarted = false
        var continued = false
        var from = record.bytesDone.takeIf { it > 0 }?.let { maxOf(0L, it - OVERLAP_BYTES) }
        while (true) {
            val before = record
            val askedFrom = from
            try {
                return client.prepareGet(url) {
                    before.headers.forEach { (key, value) -> header(key, value) }
                    if (askedFrom != null) header(HttpHeaders.Range, "bytes=$askedFrom-")
                }.execute { response -> receive(response, before, askedFrom) }
            } catch (_: DamagedTransfer) {
                rejectDamaged(before)
            } catch (_: RestartTransfer) {
                if (restarted) rejectDamaged(before)
                restarted = true
                from = null
                record = update(before.id) { it }
            } catch (_: ContinueTransfer) {
                record = update(before.id) { it }
                if (continued) {
                    if (restarted) rejectDamaged(before)
                    restarted = true
                    from = null
                } else {
                    continued = true
                    from = record.bytesDone.takeIf { it > 0 }
                }
            }
        }
    }

    private suspend fun receive(response: HttpResponse, before: DownloadRecord, askedFrom: Long?): DownloadRecord {
        val status = response.status.value
        when {
            status == 401 || status == 403 || status == 404 || status == 410 -> throw ExpiredUrl()
            status == 416 -> {
                val total = before.serverTotal
                if (before.bytesDone > 0 && total != null && before.bytesDone >= total) return finish(before.id)
                update(before.id, erased = { files.delete(before.fileName) }) { it.copy(bytesDone = 0, bytesTotal = null, serverTotal = null) }
                throw TransferFailed(status)
            }
            status !in 200..299 -> throw TransferFailed(status)
        }
        val resumable = status == 206 || response.headers[HttpHeaders.AcceptRanges].equals("bytes", ignoreCase = true)
        synchronized(lock) { running?.takeIf { it.id == before.id }?.startsOver = !resumable }
        return if (status == 206) receivePartial(response, before, askedFrom) else receiveWhole(response, before, askedFrom)
    }

    private suspend fun receiveWhole(response: HttpResponse, before: DownloadRecord, askedFrom: Long?): DownloadRecord {
        val status = response.status.value
        val length = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        val known = before.serverTotal ?: before.bytesTotal
        if (askedFrom != null && length != null && known != null && before.bytesDone > 0 && length == known - before.bytesDone)
            throw RestartTransfer()
        val name = before.fileName
        val buffer = ByteArray(BUFFER_BYTES)
        var done = 0L
        var sink: DownloadSink? = null
        var started = false
        var checked = 0L
        var reported = 0L
        try {
            val channel = response.bodyAsChannel()
            while (true) {
                awaitNoMobileData()
                val read = channel.readAvailable(buffer, 0, buffer.size)
                if (read < 0) break
                if (read == 0) continue
                if (sink == null) {
                    update(before.id) { it.copy(bytesDone = 0, bytesTotal = length ?: it.bytesTotal, serverTotal = length) }
                    sink = files.open(name, append = false)
                    started = true
                }
                sink.write(buffer, read)
                done += read
                if (done - reported >= REPORT_BYTES) {
                    reported = done
                    update(before.id) { it.copy(bytesDone = done) }
                }
                if (done - checked >= SPACE_CHECK_BYTES) {
                    checked = done
                    ensureSpace(update(before.id) { it }, grown = true)
                }
            }
        } finally {
            sink?.close()
            if (started) update(before.id) { it.copy(bytesDone = done) }
        }
        if (!started && before.bytesDone > 0) throw TransferFailed(status)
        val record = update(before.id) { it.copy(bytesDone = done, bytesTotal = length ?: it.bytesTotal, serverTotal = length) }
        validateEnd(record, done, status)
        return finish(before.id)
    }

    private suspend fun receivePartial(response: HttpResponse, before: DownloadRecord, askedFrom: Long?): DownloadRecord {
        val status = response.status.value
        val range = response.headers[HttpHeaders.ContentRange]?.let(::parseContentRange)
            ?: throw if (askedFrom != null) RestartTransfer() else DamagedTransfer()
        val total = range.total ?: (range.end + 1)
        val disk = before.bytesDone
        val end = range.end + 1
        if (askedFrom != null) {
            if (range.start > disk) throw RestartTransfer()
            if (before.serverTotal != null && before.serverTotal != total) throw RestartTransfer()
        } else {
            if (range.start != 0L) throw DamagedTransfer()
        }
        if (total < disk || end < disk) throw RestartTransfer()
        if (end == disk && total == disk && before.serverTotal != null && before.serverTotal != disk) throw RestartTransfer()
        val append = disk > 0
        val name = before.fileName
        val buffer = ByteArray(BUFFER_BYTES)
        var done = if (append) disk else 0L
        var pos = range.start
        var sink: DownloadSink? = null
        var checked = done
        var reported = done
        try {
            val channel = response.bodyAsChannel()
            while (true) {
                awaitNoMobileData()
                val read = channel.readAvailable(buffer, 0, buffer.size)
                if (read < 0) break
                if (read == 0) continue
                var at = 0
                if (pos < disk) {
                    val check = minOf(read.toLong(), disk - pos).toInt()
                    val onDisk = files.readRange(name, pos, check)
                    if (onDisk.size != check || !onDisk.contentEquals(buffer.copyOf(check))) throw RestartTransfer()
                    pos += check
                    at = check
                }
                if (at < read) {
                    if (pos >= end) throw DamagedTransfer()
                    if (sink == null) {
                        update(before.id) { it.copy(bytesDone = done, bytesTotal = total, serverTotal = total) }
                        sink = files.open(name, append = append)
                    }
                    val count = read - at
                    if (at > 0) buffer.copyInto(buffer, 0, at, read)
                    sink.write(buffer, count)
                    pos += count
                    done += count
                    if (done - reported >= REPORT_BYTES) {
                        reported = done
                        update(before.id) { it.copy(bytesDone = done) }
                    }
                    if (done - checked >= SPACE_CHECK_BYTES) {
                        checked = done
                        ensureSpace(update(before.id) { it }, grown = true)
                    }
                }
            }
        } finally {
            sink?.close()
            if (sink != null) update(before.id) { it.copy(bytesDone = done) }
        }
        if (pos < disk) throw RestartTransfer()
        if (end == disk && total > disk) {
            update(before.id) { it.copy(bytesDone = done, bytesTotal = total, serverTotal = total) }
            throw ContinueTransfer()
        }
        val record = update(before.id) { it.copy(bytesDone = done, bytesTotal = total, serverTotal = total) }
        validateEnd(record, done, status)
        return finish(before.id)
    }

    private suspend fun validateEnd(record: DownloadRecord, done: Long, status: Int) {
        val total = record.serverTotal
        if (total != null) {
            if (done < total) throw TransferFailed(status)
            if (done > total) throw DamagedTransfer()
            return
        }
        when (val end = declaredFileEnd { offset, count -> files.readRange(record.fileName, offset, count) }) {
            is FileEnd.Declared -> if (done < end.end) throw DamagedTransfer()
            FileEnd.MissingIndex -> throw DamagedTransfer()
            FileEnd.Unknown -> Unit
        }
    }

    private fun rejectDamaged(record: DownloadRecord): Nothing {
        rejectSource(record, SOURCE_STOPPED)
        throw SourceRejected()
    }

    private fun finish(id: String): DownloadRecord {
        val record = update(id) { it }
        val fault = notAFilm { offset, count -> files.readRange(record.fileName, offset, count) }
            ?: DOWNLOAD_NOT_READY.takeIf { standIn(record) } ?: return complete(record)
        rejectSource(record, fault)
        return held(id) ?: record
    }

    private fun standIn(record: DownloadRecord): Boolean {
        val length = probe?.let { runCatching { it.durationMillis(files.path(record.fileName)) }.getOrNull() }
        return standInClip(length, record.expectedTitle(all().filter { it.replaces == null }))
    }

    private fun rejectSource(record: DownloadRecord, reason: String) {
        if (record.replaces != null) { fail(record.id, reason); return }
        val rejected = if (record.pinned) record.rejected else record.rejected + listOfNotNull(record.source)
        val last = record.pinned || rejected.size >= DOWNLOAD_SOURCE_LIMIT
        update(record.id, erased = { files.delete(record.fileName) }) {
            it.copy(state = if (last) it.state else DownloadState.Queued, source = if (last) it.source else null, rejected = rejected, rejectedFor = reason,
                url = null, headers = emptyMap(), mimeType = null, bytesDone = 0, bytesTotal = null, serverTotal = null)
        }
        if (last) fail(record.id, reason) else wake.trySend(Unit)
    }

    private fun complete(record: DownloadRecord): DownloadRecord = update(record.id, erased = {
        record.previousFileName?.let(files::delete)
        record.previous?.subtitles?.forEach { files.delete(it.fileName) }
    }) { it.copy(state = DownloadState.Completed, bytesTotal = it.bytesDone, failure = null, previous = null, unchecked = true) }

    private suspend fun settle(id: String) {
        val done = held(id)?.takeIf { it.state == DownloadState.Completed } ?: return
        if (done.replaces == null) fetchSegments(done)
        val reads = listOfNotNull(probeTracks(done), fetchSubtitles(done))
        withTimeoutOrNull(settleMillis) { reads.joinAll() }
        checkLanguage(id)
    }

    private fun failsLanguage(record: DownloadRecord): Boolean =
        record.item(settingsFlow.value).tracksKnown && languages(record.profileId) != null && !hasLanguage(record)

    private fun hasLanguage(record: DownloadRecord): Boolean {
        val item = record.item(settingsFlow.value)
        return record.probed && languages(record.profileId)?.run { missing(item.tracks, item.subtitlesListed, item.namedSubtitles) == null } == true
    }

    private fun checkLanguage(id: String) {
        val record = held(id)?.takeIf { it.state == DownloadState.Completed && it.unchecked } ?: return
        if (!record.item(settingsFlow.value).tracksKnown || languages(record.profileId) == null) return
        if (!failsLanguage(record)) acceptFile(record)
        else if (rejectFile(record)) resolverValue?.rejected(record)
    }

    private fun acceptFile(file: DownloadRecord) {
        val owner = file.replaces
        if (owner == null) { change(file.id) { if (it.revision == file.revision) it.copy(unchecked = false) else it }; return }
        if (playingId == owner) return
        var old: DownloadRecord? = null
        mutate(erased = { old?.let(::eraseFiles) }) { current ->
            val live = current.records.firstOrNull { it.id == file.id }
            old = current.records.firstOrNull { it.id == owner && live != null }
            if (live == null || old == null) current
            else current.copy(records = current.records.filter { it.id != file.id }.map { if (it.id == owner) it.replacedBy(live) else it })
        }
    }

    private fun rejectFile(file: DownloadRecord): Boolean {
        val owner = file.replaces ?: file.id
        var rejected = false
        mutate(erased = { if (file.replaces != null) eraseFiles(file) }) { current ->
            rejected = current.records.any { it.id == file.id && it.revision == file.revision && it.unchecked }
            if (!rejected) return@mutate current
            val kept = current.records.firstOrNull { it.id == owner } ?: return@mutate current
            val unanswered = kept.subtitlesUnanswered || file.subtitlesUnanswered
            val counted = if (kept.picked()) kept.copy(unchecked = false) else kept.copy(unchecked = false, subtitlesUnanswered = unanswered,
                unfit = (kept.unfit + file.unfit + listOfNotNull(file.source)).distinct(),
                replacementBytes = kept.replacementBytes + if (file.replaces != null) file.bytesDone else 0)
            val next = if (hasLanguage(kept)) null else counted.replacement()
            val updated = if (next == null) counted else counted.copy(replacements = counted.replacements + 1)
            current.copy(records = current.records.filter { it.id == owner || it.id != file.id }.map { if (it.id == owner) updated else it } +
                listOfNotNull(next))
        }
        if (!rejected) return false
        wake.trySend(Unit)
        return true
    }

    private fun fail(id: String, message: String?) {
        val record = update(id) { it }
        if (record.replaces != null) { if (record.source == null) remove(setOf(id)) else rejectFile(record); return }
        val previous = record.previous
        if (previous == null) {
            update(id) { it.copy(state = DownloadState.Failed, failure = message ?: "The download failed.") }
            return
        }
        update(id, erased = {
            files.delete(record.fileName)
            record.subtitles.forEach { files.delete(it.fileName) }
        }) {
            it.copy(state = DownloadState.Completed, revision = previous.revision, source = previous.source, mimeType = previous.mimeType,
                bytesDone = previous.bytes, bytesTotal = previous.bytes, subtitles = previous.subtitles, tracks = previous.tracks,
                subtitlesFetched = previous.subtitlesFetched, subtitlesUnanswered = previous.subtitlesUnanswered, probeVersion = previous.probeVersion,
                subtitlesListed = previous.subtitlesListed, unchecked = false, previous = null, url = null, headers = emptyMap(), retryAtMillis = null,
                serverTotal = null, endsAtMillis = previous.endsAtMillis,
                failure = "Couldn't ${if (previous.again) "download again" else "switch source"}: ${message ?: "the download failed."}")
        }
    }

    private fun probeTracks(record: DownloadRecord): Job? {
        val probe = probe ?: return null
        if (!synchronized(lock) { probing.add(record.id) }) return null
        val path = files.path(record.fileName)
        return scope.launch {
            try {
                val read = try { probe.tracks(path) } catch (error: CancellationException) { throw error } catch (_: Exception) { null }
                change(record.id) {
                    if (it.revision == record.revision) it.copy(tracks = read?.tracks ?: it.tracks, subtitlesListed = read?.subtitlesListed == true,
                        probeVersion = DOWNLOAD_PROBE_VERSION) else it
                }
                checkLanguage(record.id)
            } finally {
                synchronized(lock) { probing.remove(record.id) }
            }
        }
    }

    private fun fetchPendingSubtitles() {
        permitted().filter { it.state == DownloadState.Completed && !it.subtitlesFetched }.forEach { fetchSubtitles(it) }
    }

    fun waitedForSubtitles(file: DownloadRecord): Boolean =
        file.subtitlesUnanswered || file.replaces?.let(::held)?.subtitlesUnanswered == true

    private fun fetchSubtitles(record: DownloadRecord): Job? {
        if (record.subtitlesFetched || !online || subtitleFetcherFor(record) == null) return null
        if (!synchronized(lock) { fetchingSubtitles.add(record.id) }) return null
        val firstAnswer = Job()
        scope.launch {
            try {
                val pauses = if (waitedForSubtitles(record)) emptyList() else subtitlePauses
                for (pause in pauses) {
                    if (!askForSubtitles(record, last = false)) return@launch
                    firstAnswer.complete()
                    delay(pause)
                }
                askForSubtitles(record, last = true)
            } finally {
                synchronized(lock) { fetchingSubtitles.remove(record.id) }
                firstAnswer.complete()
            }
        }
        return firstAnswer
    }

    private fun subtitleFetcherFor(record: DownloadRecord): DownloadSubtitleFetcher? =
        subtitleFetcherValue?.takeIf { settingsFlow.value.downloadSubtitles && it.accepts(record.profileId) }

    private suspend fun askForSubtitles(asked: DownloadRecord, last: Boolean): Boolean {
        val record = held(asked.id)?.takeIf { it.revision == asked.revision && it.state == DownloadState.Completed } ?: return false
        val fetcher = subtitleFetcherFor(record) ?: return false
        val found = try { if (record.subtitlesUnanswered) lateSubtitles.withLock { fetcher.fetch(record) } else fetcher.fetch(record) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { return !last }
        if (held(record.id)?.revision != record.revision) return false
        var stored = true
        found.files.forEach { (subtitle, content) ->
            if (content.isNotEmpty() && !storeSubtitle(record.id, subtitle, content)) stored = false
        }
        if (!stored) return false
        val passes = held(record.id)?.let(::hasLanguage) == true
        if (!found.complete && !passes && !last) return true
        change(record.id) {
            if (it.revision == record.revision) it.copy(subtitlesFetched = found.complete, subtitlesUnanswered = !found.complete) else it
        }
        if (passes && remove(all().filter { it.replaces == record.id }.map { it.id }.toSet())) { requeueWaiting(); wake.trySend(Unit) }
        checkLanguage(record.id)
        return false
    }

    private fun fetchPendingSegments() {
        permitted().filter { it.replaces == null && it.state == DownloadState.Completed && it.segments == null }.forEach(::fetchSegments)
    }

    private fun fetchSegments(record: DownloadRecord) {
        if (record.segments != null) return
        val fetcher = segmentFetcherValue?.takeIf { it.accepts(record.profileId) } ?: return
        if (!online) return
        if (!synchronized(lock) { fetchingSegments.add(record.id) }) return
        scope.launch {
            try {
                val fetched = try { fetcher.fetch(record) } catch (error: CancellationException) { throw error } catch (_: Exception) { return@launch }
                storeSegments(record.id, fetched)
            } finally {
                synchronized(lock) { fetchingSegments.remove(record.id) }
            }
        }
    }

    private fun requeueWaiting() {
        mutate { current ->
            val allowed = allowed(current.settings.settings())
            current.copy(records = current.records.map {
                if (it.state == DownloadState.WaitingForSpace || it.state == DownloadState.WaitingForNetwork && allowed) it.copy(state = DownloadState.Queued) else it
            })
        }
    }

    private fun remove(ids: Set<String>, evicted: Boolean = false): Boolean {
        var gone: List<DownloadRecord> = emptyList()
        var stopped: Job? = null
        mutate(erased = { stopped?.cancel(); gone.forEach(::eraseFiles) }) { current ->
            gone = current.records.filter { it.id in ids || it.replaces in ids }
            stopped = running?.takeIf { active -> gone.any { it.id == active.id } }?.job
            val counted = if (evicted) gone.filter { it.replaces == null }.groupingBy { it.profileId }.eachCount() else emptyMap()
            current.copy(records = current.records - gone.toSet(), evictions = current.evictions.counting(counted))
        }
        return gone.isNotEmpty()
    }

    private fun eraseFiles(record: DownloadRecord) = record.fileNames.forEach(files::delete)

    private fun interrupt(id: String, erased: () -> Unit = {}, transform: (DownloadRecord) -> DownloadRecord): DownloadRecord? {
        var stopped: Job? = null
        return change(id, erased = { stopped?.cancel(); erased() }) { record ->
            transform(record).also { stopped = running?.takeIf { it.id == id }?.job }
        }
    }

    private fun update(id: String, erased: () -> Unit = {}, transform: (DownloadRecord) -> DownloadRecord): DownloadRecord =
        change(id, erased) { if (it.state in RUNNING) transform(it) else throw CancellationException("interrupted") }
            ?: throw CancellationException("removed")

    private fun change(id: String, erased: () -> Unit = {}, transform: (DownloadRecord) -> DownloadRecord): DownloadRecord? {
        var changed: DownloadRecord? = null
        mutate(erased) { current ->
            current.copy(records = current.records.map { record ->
                if (record.id == id) transform(record).also { changed = it } else record
            })
        }
        return changed
    }

    private fun mutate(erased: () -> Unit = {}, transform: (DownloadBook) -> DownloadBook) {
        val changed = synchronized(lock) {
            val next = transform(book)
            if (next == book) false else { book = next; true }
        }
        if (!changed) return
        erased()
        publish()
        saves.trySend(Unit)
    }

    private fun publish() = synchronized(publishing) {
        val current = synchronized(lock) { book }
        val settings = current.settings.settings()
        settingsFlow.value = settings
        val replaced = current.records.filter { it.state in REPLACING }.mapNotNull { it.replaces }.toSet()
        val everyone = current.seesEveryone()
        val (listed, unlisted) = current.records.filter { it.replaces == null }.partition { current.lists(it) }
        itemFlow.value = listed.map { it.item(settings, replacing = it.id in replaced) }
        overviewFlow.value = current.overview(listed, if (everyone) unlisted else emptyList(), everyone, settings)
        storageFlow.value = current.storage(everyone)
        evictionFlow.value = if (everyone) current.evicted + current.evictions.values.sum() else current.evictions[viewer?.invoke()] ?: 0
        transferFlow.value = current.transfers()
        announce()
    }

    private fun DownloadBook.overview(listed: List<DownloadRecord>, others: List<DownloadRecord>, everyone: Boolean, settings: DownloadSettings): DownloadOverview {
        val profiles = others.filter { it.profileId != viewer?.invoke() }.groupBy { it.profileId }
            .map { (id, records) -> ProfileDownloads(id, owners[id]?.name, records.map { it.item(settings) }) }
            .sortedWith(compareBy({ it.name == null }, { it.name?.lowercase() }, { it.profileId }))
        val gone = (listed + others).mapTo(mutableSetOf()) { it.id }
        val elsewhere = if (everyone) parked.flatMap { it.records } else emptyList()
        return DownloadOverview(profiles, share(records.filter { it.id in gone || it.replaces in gone }), share(elsewhere).takeIf { it.count > 0 })
    }

    private fun share(records: List<DownloadRecord>) = DownloadShare(records.count { it.replaces == null }, records.sumOf { it.storedBytes })

    private fun DownloadBook.storage(everyone: Boolean): DownloadStorage {
        val free = files.freeBytes()
        val stored = everyRecord.sumOf { it.storedBytes }
        val shown = if (everyone) stored else viewer?.invoke().let { profile -> records.filter { it.profileId == profile }.sumOf { it.storedBytes } }
        return DownloadStorage(shown, free, stored + free)
    }

    private fun DownloadBook.transfers(): DownloadTransfers {
        val left = records.filter { it.replaces == null && allows(it) && (it.state == DownloadState.Queued || it.state in RUNNING) }
        val current = left.firstOrNull { it.state in RUNNING } ?: return DownloadTransfers(left.size)
        val seen = viewer?.invoke()
        val named = if (seen == null) owners.values.none { it.kids == true } else lists(current) || seesEveryone()
        return DownloadTransfers(left.size, current.card.title.takeIf { named }, current.seriesTitle?.takeIf { named }, current.bytesDone, current.bytesTotal, running = true)
    }

    private fun save() = synchronized(saving) {
        val current = synchronized(lock) { book }
        runCatching { files.writeBook(codec.encodeToString(DownloadBook.serializer(), current)) }
    }

    fun flush() = save()

    private fun load(): DownloadBook {
        val stored = runCatching { files.readBook()?.let { codec.decodeFromString(DownloadBook.serializer(), it) } }.getOrNull() ?: DownloadBook()
        return stored.changingEvery { it.stopped().copy(bytesDone = files.size(it.fileName)) }
    }

    private companion object {
        const val SPACE_CHECK_BYTES = 8L shl 20
        const val REPORT_BYTES = 512L shl 10
        const val BUFFER_BYTES = 64 * 1024
        const val OVERLAP_BYTES = 64L * 1024
        const val SMART_FIRST_RETRY_MILLIS = 60L * 60_000L
        const val SMART_SECOND_RETRY_MILLIS = 3L * 60L * 60_000L
        const val SMART_LATER_RETRY_MILLIS = 6L * 60L * 60_000L
        const val SMART_SOURCE_WAIT_MILLIS = 3L * 24L * 60L * 60_000L
        val PENDING = setOf(DownloadState.Queued, DownloadState.WaitingForNetwork, DownloadState.Resolving, DownloadState.Downloading)
        val RUNNING = setOf(DownloadState.Resolving, DownloadState.Downloading)
        val REPLACING = setOf(DownloadState.Queued, DownloadState.Resolving, DownloadState.Downloading)
    }
}

