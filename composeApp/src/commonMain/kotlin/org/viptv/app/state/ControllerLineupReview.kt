package org.viptv.app.state

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.viptv.app.connection.*

internal sealed interface ReviewAction {
    data object Open : ReviewAction
    data object Close : ReviewAction
    data object ShowAll : ReviewAction
    data object Add : ReviewAction
    data object Undo : ReviewAction
    data object Refresh : ReviewAction
    data class Choose(val number: Int, val id: String) : ReviewAction {
        override fun toString() = "Choose(number=$number)"
    }
}

internal enum class ReviewWrite { Add, Undo }

internal class ReviewRequest(val write: ReviewWrite? = null)
internal class ReviewVisit

internal enum class ReviewProblem(val message: String) {
    Read("Could not load missing channels."),
    Add("Could not add channels. Try again."),
    Undo("Could not undo the last addition. Try again."),
    Changed("The lineup changed. Review it again."),
    InvalidUndo("This addition can’t be undone."),
    Uncertain("Could not confirm the change. Refresh to check your lineup."),
    Unavailable("Channel review is unavailable."),
    Forbidden("You don’t have permission to change this lineup.");

    val refused get() = this == Forbidden || this == Unavailable
    val refresh get() = this == Changed || this == InvalidUndo || this == Uncertain
}

internal fun channelCount(count: Int) = if (count == 1) "1 channel" else "$count channels"

@Immutable
data class LineupReview internal constructor(
    internal val profile: String,
    internal val accessEpoch: Long,
    internal val visit: ReviewVisit? = null,
    internal val snapshot: LineupGaps? = null,
    internal val choices: Map<Int, String> = emptyMap(),
    internal val showAll: Boolean = false,
    internal val request: ReviewRequest? = null,
    internal val addition: LineupAddition? = null,
    internal val removed: Int? = null,
    internal val problem: ReviewProblem? = null,
) {
    internal val open get() = visit != null
    internal val saving get() = request?.write
    internal val canUndo get() = choices.isEmpty() && addition != null && request == null

    internal val result: String? get() = addition?.let { "Added ${channelCount(it.added)}." } ?: removed?.let { "Removed ${channelCount(it)}." }

    internal fun dismissed() = copy(visit = null, snapshot = null, choices = emptyMap(), showAll = false, problem = null,
        request = request?.takeIf { it.write != null })

    override fun toString() = "LineupReview(open=$open, checked=${choices.size})"

    internal fun choose(number: Int, id: String): LineupReview {
        if (snapshot?.offers(number, id) != true) return this
        val checked = choices[number]
        if (checked == null && choices.size >= MaxGapChoices) return this
        return copy(choices = if (checked == id) choices - number else choices + (number to id), problem = null)
    }
}

private val ApplicationState.canReview: Boolean
    get() = !localMode && selectedProfile != null && !policyRefreshNeeded && !integrationParentBlocked &&
        (accountAccess?.managesSources ?: managesOwnIntegrations)

private val LiveViewSettings.reviewable: Boolean get() = mode == "lineup" && activeLineupId == ReviewLineupId

internal suspend fun ApplicationController.recheckLineupReview(remote: RemoteConnection) {
    val state = mutable.value
    val settings = state.liveOrganize.settings
    if (!settings.reviewable || !state.liveOrganize.reviewSupported || !state.canReview) return
    val epoch = remote.accountAccessEpoch
    val catalog = readOr(null) { remote.liveLineups() } ?: return
    if (connection !== remote || remote.accountAccessEpoch != epoch) return
    updateState { next ->
        if (state.selectedProfile != next.selectedProfile || next.liveOrganize.settings != settings) next
        else next.copy(liveOrganize = next.liveOrganize.copy(review = next.lineupReviewOffer(remote, settings, catalog.gapReview == true)))
    }
}

private fun LiveOrganizeState.clearReviewMessage() = copy(
    notice = notice?.takeUnless { it == review?.result },
    error = error?.takeUnless { it == review?.problem?.message },
)

internal fun ApplicationState.withoutLineupReview(): ApplicationState =
    copy(liveOrganize = liveOrganize.clearReviewMessage().copy(review = null,
        busy = liveOrganize.busy && liveOrganize.review?.saving == null))

internal fun ApplicationState.keepingOwnReview(before: ApplicationState): ApplicationState {
    val review = liveOrganize.review ?: return this
    if (review.profile != selectedProfile || !liveOrganize.settings.reviewable || !canReview ||
        before.accountIdentity?.id != accountIdentity?.id || before.sourceIntegrations.revision != sourceIntegrations.revision ||
        before.livePage !== livePage && livePage?.mode != null && (livePage.mode != "lineup" || livePage.lineup_id != ReviewLineupId))
        return withoutLineupReview()
    return if (before.screen != screen && review.open)
        copy(liveOrganize = liveOrganize.copy(review = review.dismissed())) else this
}

internal fun ApplicationState.lineupReviewOffer(remote: RemoteConnection, settings: LiveViewSettings, offered: Boolean): LineupReview? {
    if (!offered || !settings.reviewable || !canReview) return null
    return liveOrganize.review?.takeIf { it.profile == selectedProfile && it.accessEpoch == remote.accountAccessEpoch }?.dismissed()
        ?: LineupReview(requireNotNull(selectedProfile), remote.accountAccessEpoch)
}

internal fun ApplicationController.lineupReview(shown: LineupReview, action: ReviewAction) {
    val remote = connection ?: return
    val state = mutable.value
    val active = state.liveOrganize.review ?: return
    val closing = action == ReviewAction.Close && shown.visit != null && active.visit === shown.visit
    if ((!closing && active !== shown) || !state.canReview || !state.liveOrganize.settings.reviewable ||
        state.selectedProfile != shown.profile || remote.accountAccessEpoch != shown.accessEpoch) return
    if (!shown.open && action != ReviewAction.Open) return
    if (action != ReviewAction.Close && (state.liveOrganize.busy || shown.request != null || shown.problem?.refused == true)) return
    when (action) {
        ReviewAction.Open -> if (!shown.open) readLineupGaps(remote, shown)
        ReviewAction.Close -> setReview(active, active.dismissed().takeUnless { active.problem?.refused == true })
        ReviewAction.Refresh -> if (shown.problem == ReviewProblem.Read || shown.problem?.refresh == true) {
            readLineupGaps(remote, shown)
            if (shown.problem.refresh) refreshReviewedDirectory()
        }
        ReviewAction.Add -> if (shown.choices.isNotEmpty() && shown.snapshot != null) saveGaps(remote, shown, ReviewWrite.Add)
        ReviewAction.Undo -> if (shown.canUndo) saveGaps(remote, shown, ReviewWrite.Undo)
        ReviewAction.ShowAll -> if (shown.snapshot != null) setReview(shown, shown.copy(showAll = !shown.showAll))
        is ReviewAction.Choose -> setReview(shown, shown.choose(action.number, action.id))
    }
}

private fun ApplicationController.setReview(expected: LineupReview, next: LineupReview?) = updateState {
    val organizer = if (!expected.open && next?.open == true) it.liveOrganize.clearReviewMessage() else it.liveOrganize
    if (organizer.review !== expected) return@updateState it
    val finishedOffPanel = !expected.open && expected.saving != null && next?.saving == null
    it.copy(liveOrganize = organizer.copy(
        review = next, busy = next?.saving != null || expected.saving == null && organizer.busy,
        error = if (finishedOffPanel) next?.problem?.message else organizer.error,
        notice = if (finishedOffPanel) next?.result?.takeIf { next.problem == null } else organizer.notice,
    ))
}

private fun ApplicationController.readLineupGaps(remote: RemoteConnection, shown: LineupReview) {
    val pending = shown.copy(visit = shown.visit ?: ReviewVisit(), request = ReviewRequest(), problem = null)
    setReview(shown, pending)
    scope.launch {
        if (mutable.value.liveOrganize.review !== pending) return@launch
        val snapshot = try { remote.lineupGaps() }
        catch (error: Throwable) {
            currentCoroutineContext().ensureActive()
            if (mutable.value.liveOrganize.review === pending) failReview(remote, pending, error)
            return@launch
        }
        if (connection === remote && mutable.value.selectedProfile == shown.profile && remote.accountAccessEpoch == shown.accessEpoch)
            setReview(pending, pending.copy(snapshot = snapshot, request = null))
    }
}

private fun ApplicationController.saveGaps(remote: RemoteConnection, shown: LineupReview, write: ReviewWrite) {
    val request = ReviewRequest(write)
    setReview(shown, shown.copy(request = request, problem = null))
    fun current() = mutable.value.liveOrganize.review?.takeIf {
        it.request === request && connection === remote && remote.accountAccessEpoch == it.accessEpoch &&
            mutable.value.selectedProfile == it.profile && mutable.value.canReview
    }
    scope.launch {
        if (current() == null) return@launch
        val saved = try {
            when (write) {
                ReviewWrite.Add -> {
                    val batch = remote.addLineupGaps(requireNotNull(shown.snapshot), shown.choices)
                    current()?.copy(addition = batch, removed = null)
                }
                ReviewWrite.Undo -> {
                    val count = remote.undoLineupAddition(requireNotNull(shown.addition))
                    current()?.copy(addition = null, removed = count)
                }
            }
        } catch (error: Throwable) {
            currentCoroutineContext().ensureActive()
            current()?.let { failReview(remote, it, error) }
            return@launch
        }
        val completed = saved?.copy(request = null, choices = emptyMap(), snapshot = null) ?: return@launch
        setReview(current() ?: return@launch, completed)
        if (completed.open) readLineupGaps(remote, completed)
        refreshReviewedDirectory()
    }
}

private fun ApplicationController.refreshReviewedDirectory() {
    if (mutable.value.screen == Screen.Live) reloadLiveDirectory()
    else updateState { it.unanswered(Screen.Live) }
}

private fun ApplicationController.failReview(remote: RemoteConnection, shown: LineupReview, error: Throwable) {
    if (connection !== remote || remote.accountAccessEpoch != shown.accessEpoch || mutable.value.selectedProfile != shown.profile) return
    val failure = error as? RemoteFailure
    if (failure?.sessionExpired == true) return expireSession(remote, null)
    val problem = when (failure?.status) {
        403 -> ReviewProblem.Forbidden
        404 -> ReviewProblem.Unavailable
        409 -> when (shown.saving) {
            ReviewWrite.Add -> ReviewProblem.Changed
            ReviewWrite.Undo -> ReviewProblem.InvalidUndo
            null -> ReviewProblem.Read
        }
        400, 401, 429 -> when (shown.saving) {
            ReviewWrite.Add -> ReviewProblem.Add
            ReviewWrite.Undo -> ReviewProblem.Undo
            null -> ReviewProblem.Read
        }
        else -> if (shown.saving == null) ReviewProblem.Read else ReviewProblem.Uncertain
    }
    val settled = shown.copy(request = null, problem = problem)
    setReview(shown, if (problem.refused || problem.refresh)
        settled.copy(snapshot = null, choices = emptyMap(), addition = null, removed = null, showAll = false) else settled)
}
