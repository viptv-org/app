package org.viptv.app.state

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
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
    data class Choose(val number: Int, val id: String) : ReviewAction
}

internal enum class ReviewWrite { Add, Undo }

internal class ReviewRequest(val write: ReviewWrite? = null)

@Immutable
data class LineupReview internal constructor(
    internal val profile: String,
    internal val accessEpoch: Long,
    internal val open: Boolean = false,
    internal val snapshot: LineupGaps? = null,
    internal val choices: Map<Int, String> = emptyMap(),
    internal val showAll: Boolean = false,
    internal val request: ReviewRequest? = null,
    internal val addition: LineupAddition? = null,
    internal val removed: Int? = null,
) {
    internal val saving get() = request?.write
    internal val canUndo get() = choices.isEmpty() && addition != null && request == null

    internal fun dismissed() = copy(open = false, snapshot = null, choices = emptyMap(), showAll = false,
        request = request?.takeIf { it.write != null })

    override fun toString() = "LineupReview(open=$open, checked=${choices.size})"

    internal fun choose(number: Int, id: String): LineupReview {
        if (snapshot?.offers(number, id) != true) return this
        val checked = choices[number]
        if (checked == null && choices.size >= MaxGapChoices) return this
        return copy(choices = if (checked == id) choices - number else choices + (number to id))
    }
}

private val ApplicationState.canReview: Boolean
    get() = !localMode && selectedProfile != null && !policyRefreshNeeded && !integrationParentBlocked &&
        (accountAccess?.managesSources ?: managesOwnIntegrations)

private val LiveViewSettings.reviewable: Boolean get() = mode == "lineup" && activeLineupId == ReviewLineupId

internal fun ApplicationState.withoutLineupReview(): ApplicationState =
    copy(liveOrganize = liveOrganize.copy(review = null, busy = liveOrganize.busy && liveOrganize.review?.saving == null))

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
    if (state.liveOrganize.review !== shown || !state.canReview || !state.liveOrganize.settings.reviewable ||
        state.selectedProfile != shown.profile || remote.accountAccessEpoch != shown.accessEpoch) return
    if (!shown.open && action != ReviewAction.Open) return
    if (action != ReviewAction.Close && (state.liveOrganize.busy || shown.request != null)) return
    when (action) {
        ReviewAction.Open -> if (!shown.open) readLineupGaps(remote, shown)
        ReviewAction.Close -> setReview(shown, shown.dismissed())
        ReviewAction.Add -> if (shown.choices.isNotEmpty() && shown.snapshot != null) saveGaps(remote, shown, ReviewWrite.Add)
        ReviewAction.Undo -> if (shown.canUndo) saveGaps(remote, shown, ReviewWrite.Undo)
        ReviewAction.ShowAll -> if (shown.snapshot != null) setReview(shown, shown.copy(showAll = !shown.showAll))
        is ReviewAction.Choose -> setReview(shown, shown.choose(action.number, action.id))
    }
}

private fun ApplicationController.setReview(expected: LineupReview, next: LineupReview) = updateState {
    if (it.liveOrganize.review !== expected) it else it.copy(liveOrganize = it.liveOrganize.copy(
        review = next, busy = next.saving != null || expected.saving == null && it.liveOrganize.busy))
}

private fun ApplicationController.readLineupGaps(remote: RemoteConnection, shown: LineupReview) {
    val pending = shown.copy(open = true, request = ReviewRequest())
    setReview(shown, pending)
    scope.launch {
        if (mutable.value.liveOrganize.review !== pending) return@launch
        val snapshot = try { remote.lineupGaps() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        if (connection === remote && mutable.value.selectedProfile == shown.profile && remote.accountAccessEpoch == shown.accessEpoch)
            setReview(pending, pending.copy(snapshot = snapshot, request = null))
    }
}

private fun ApplicationController.saveGaps(remote: RemoteConnection, shown: LineupReview, write: ReviewWrite) {
    val request = ReviewRequest(write)
    setReview(shown, shown.copy(request = request))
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
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            current()?.let { setReview(it, it.copy(request = null)) }
            return@launch
        }
        val completed = saved?.copy(request = null, choices = emptyMap(), snapshot = null) ?: return@launch
        setReview(current() ?: return@launch, completed)
        if (completed.open) readLineupGaps(remote, completed)
        if (mutable.value.screen == Screen.Live) refreshLive()
    }
}
