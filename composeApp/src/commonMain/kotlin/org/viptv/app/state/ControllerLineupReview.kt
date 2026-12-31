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
    data class Choose(val number: Int, val id: String) : ReviewAction
}

@Immutable
data class LineupReview internal constructor(
    internal val profile: String,
    internal val accessEpoch: Long,
    internal val open: Boolean = false,
    internal val snapshot: LineupGaps? = null,
    internal val choices: Map<Int, String> = emptyMap(),
    internal val showAll: Boolean = false,
) {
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
    copy(liveOrganize = liveOrganize.copy(review = null))

internal fun ApplicationState.keepingOwnReview(before: ApplicationState): ApplicationState {
    val review = liveOrganize.review ?: return this
    if (review.profile != selectedProfile || !liveOrganize.settings.reviewable || !canReview ||
        before.accountIdentity?.id != accountIdentity?.id || before.sourceIntegrations.revision != sourceIntegrations.revision ||
        before.livePage !== livePage && livePage?.mode != null && (livePage.mode != "lineup" || livePage.lineup_id != ReviewLineupId))
        return withoutLineupReview()
    return this
}

internal fun ApplicationState.lineupReviewOffer(remote: RemoteConnection, settings: LiveViewSettings, offered: Boolean): LineupReview? {
    if (!offered || !settings.reviewable || !canReview) return null
    return LineupReview(requireNotNull(selectedProfile), remote.accountAccessEpoch)
}

internal fun ApplicationController.lineupReview(shown: LineupReview, action: ReviewAction) {
    val remote = connection ?: return
    val state = mutable.value
    if (state.liveOrganize.review !== shown || state.liveOrganize.busy || !state.canReview || !state.liveOrganize.settings.reviewable ||
        state.selectedProfile != shown.profile || remote.accountAccessEpoch != shown.accessEpoch) return
    if (!shown.open && action != ReviewAction.Open) return
    when (action) {
        ReviewAction.Open -> if (!shown.open) readLineupGaps(remote, shown)
        ReviewAction.Close -> setReview(shown, LineupReview(shown.profile, shown.accessEpoch))
        ReviewAction.ShowAll -> if (shown.snapshot != null) setReview(shown, shown.copy(showAll = !shown.showAll))
        is ReviewAction.Choose -> setReview(shown, shown.choose(action.number, action.id))
    }
}

private fun ApplicationController.setReview(expected: LineupReview, next: LineupReview) = updateState {
    if (it.liveOrganize.review !== expected) it else it.copy(liveOrganize = it.liveOrganize.copy(review = next))
}

private fun ApplicationController.readLineupGaps(remote: RemoteConnection, shown: LineupReview) {
    val pending = shown.copy(open = true)
    setReview(shown, pending)
    scope.launch {
        val snapshot = try { remote.lineupGaps() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        if (connection === remote && mutable.value.selectedProfile == shown.profile && remote.accountAccessEpoch == shown.accessEpoch)
            setReview(pending, pending.copy(snapshot = snapshot))
    }
}
