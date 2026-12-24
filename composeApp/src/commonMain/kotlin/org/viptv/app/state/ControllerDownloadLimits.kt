package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.connection.revisions
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadState
import org.viptv.engine.wire.Card
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal const val DOWNLOAD_NOT_ALLOWED = "This title is no longer available on this profile."

private const val TITLES_AT_ONCE = 4
private const val POLICY = "policy"
private val ANSWER_TIMEOUT = 20.seconds
private val WATCH_INTERVAL = 30.seconds
private val TRANSFERRING = setOf(DownloadState.Resolving, DownloadState.Downloading)

internal val RemoteFailure.refusesTitle: Boolean get() = status == 403 && code == null

internal class DownloadLimitRounds(private val time: TimeSource) {
    var job: Job? = null
    var owner: QuietOwner? = null
        set(value) { if (field != value) { pause = Duration.ZERO; ended = null }; field = value }
    private var pause = Duration.ZERO
    private var ended: TimeMark? = null

    fun untilNext(): Duration = ended?.let { (pause - it.elapsedNow()).coerceAtLeast(Duration.ZERO) } ?: Duration.ZERO

    fun finished() {
        val calm = ended?.let { it.elapsedNow() > pause * 3 } ?: true
        pause = if (calm) FIRST_PAUSE else (pause * 2).coerceAtMost(LONGEST_PAUSE)
        ended = time.markNow()
    }

    private companion object {
        val FIRST_PAUSE = 15.seconds
        val LONGEST_PAUSE = 10.minutes
    }
}

internal suspend fun ApplicationController.watchDownloadLimits() {
    mutable.map { state ->
        state.playback?.downloadId() != null || state.downloads.any { it.profileId == state.selectedProfile && it.state in TRANSFERRING }
    }.distinctUntilChanged().collectLatest { busy ->
        while (busy) { delay(WATCH_INTERVAL); if (downloadsOnline()) followDownloadLimits(moved = true) }
    }
}

internal fun ApplicationController.downloadRefused(record: DownloadRecord) {
    downloadEngine?.askAgain(record.id)
    followDownloadLimits(moved = true)
}

internal fun ApplicationController.followDownloadLimits(moved: Boolean = false) {
    val engine = downloadEngine ?: return
    val remote = connection ?: return
    if (local != null) return
    val state = mutable.value
    val owner = QuietOwner(remote, null, state.selectedProfile ?: return)
    val kids = state.profileManagement?.profiles?.find { it.id == owner.profile }?.kids ?: return
    if (!kids) { engine.liftLimits(owner.profile); return }
    if (!moved && freshness.knownRevisions()?.get(POLICY)?.let { engine.limitsKnown(owner.profile, it) } == true) return
    val rounds = downloadLimits
    if (rounds.job?.isActive == true && rounds.owner == owner) return
    rounds.job?.cancel()
    rounds.owner = owner
    rounds.job = scope.launch {
        try {
            do {
                delay(rounds.untilNext())
                val settled = !current(owner) || askDownloadLimits(owner, remote, engine)
            } while (!settled && current(owner) && freshness.active())
        }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { }
    }
}

private suspend fun ApplicationController.askDownloadLimits(owner: QuietOwner, remote: RemoteConnection, engine: DownloadEngine): Boolean {
    var policy = remote.revisions(owner.profile)?.get(POLICY) ?: return true
    if (!current(owner)) return true
    val open = engine.undecided(owner.profile, policy)
    for (titles in open.groupBy { it.askedCard().let { card -> cardLookupKey(card) to card.provider_id } }.values.chunked(TITLES_AT_ONCE)) {
        val answers = coroutineScope { titles.map { async { remote.verdictsFor(it) } }.awaitAll() }
        // A title's answer belongs to the profile the server had open, so the profile is confirmed before the answer counts.
        val now = remote.revisions(owner.profile)?.get(POLICY) ?: return true
        if (!current(owner)) return true
        engine.decide(policy, answers.fold(emptyMap()) { all, some -> all + some })
        leaveRefusedDownload(engine)
        policy = now
    }
    engine.limit(owner.profile, policy)
    leaveRefusedDownload(engine)
    if (open.isNotEmpty()) downloadLimits.finished()
    return engine.limitsKnown(owner.profile, policy)
}

private fun DownloadRecord.askedCard(): Card = card.parent_identity?.let { parent ->
    Card(parent, provider_id = card.provider_id, title = seriesTitle ?: card.title, badges = emptyList(), metadata_origin = card.metadata_origin)
} ?: card

private suspend fun RemoteConnection.verdictsFor(records: List<DownloadRecord>): Map<String, Boolean> = try {
    withTimeoutOrNull(ANSWER_TIMEOUT) {
        val asked = records.first().askedCard()
        if (asked.identity.kind == "series" && records.any { it.card.parent_identity != null }) episodeVerdicts(asked, records)
        else { detail(asked, 0, 1); records.associate { it.id to true } }
    }.orEmpty()
}
catch (error: CancellationException) { throw error }
catch (error: Exception) {
    if (error is RemoteFailure && error.refusesTitle) records.associate { it.id to false } else emptyMap()
}

private suspend fun RemoteConnection.episodeVerdicts(series: Card, records: List<DownloadRecord>): Map<String, Boolean> {
    val missing = records.toMutableList()
    var total = 0L
    for (page in 0 until EPISODE_PAGE_COUNT) {
        val offset = page * EPISODE_PAGE_LIMIT
        val read = detail(series, offset, EPISODE_PAGE_LIMIT)
        total = read.seasons.sumOf { it.episode_count }
        missing.removeAll { record -> read.episodes.any { cardLookupKey(it) == cardLookupKey(record.card) || sameEpisodeCoordinates(it, record.card) } }
        if (missing.isEmpty() || offset + EPISODE_PAGE_LIMIT >= total) break
    }
    if (total == 0L) return emptyMap()
    return records.associate { it.id to (it !in missing) }
}

private fun ApplicationController.leaveRefusedDownload(engine: DownloadEngine) {
    val playing = mutable.value.playback?.downloadId() ?: return
    if (!engine.withheld(playing)) return
    closePlayer()
    if (mutable.value.screen in PLAYBACK_FLOW_SCREENS) returnTo(mutable.value.detailReturnScreen)
    updateState { it.copy(detail = null, detailShell = false, detailHistory = emptyList()) }
    showNotice(DOWNLOAD_NOT_ALLOWED)
}
