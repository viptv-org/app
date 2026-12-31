package org.viptv.app.features.live

import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import org.viptv.app.state.*

internal class ReviewControls(val open: () -> Unit) {
    val opener = FocusRequester()
    val section = FocusRequester()
}

@Composable
internal fun LiveOrganizer(state: LiveOrganizeState, controller: ApplicationController, television: Boolean, onClose: () -> Unit) {
    val review = state.review
    val controls = remember(controller) { ReviewControls {
        controller.state.value.liveOrganize.review?.let { controller.lineupReview(it, ReviewAction.Open) }
    } }
    val close = {
        val current = controller.state.value.liveOrganize.review
        if (current?.open == true) controller.lineupReview(current, ReviewAction.Close) else onClose()
    }
    DisposableEffect(controller) {
        onDispose {
            controller.state.value.liveOrganize.review?.takeIf { it.open }?.let { controller.lineupReview(it, ReviewAction.Close) }
        }
    }
    if (television) {
        TvLiveOrganizeScreen(
            state = state,
            reviewControls = controls,
            onClose = close,
            onRefresh = controller::loadLiveOrganize,
            onUpdateSettings = controller::updateLiveViewSettings,
            onToggleCategory = controller::toggleLiveCategoryHidden,
            onBulkSetHidden = controller::bulkSetLiveCategoriesHidden,
            onPreviewLineup = { id, sensitivity, preserve -> controller.previewLiveLineup(id, sensitivity, preserve) },
            onApplyLineup = { id, sensitivity, preserve -> controller.applyLiveLineup(id, sensitivity, preserve) },
            onStartHealthCheck = { controller.startLiveHealthCheck() },
            onRefreshHealthCheck = controller::askForLiveHealth,
            onPollHealthCheck = controller::pollLiveHealth,
            onRunEpgHeal = controller::runLiveEpgHeal,
            onCancelHealthCheck = controller::cancelLiveHealthCheck,
        )
    } else {
        LiveOrganizeScreen(
            state = state,
            reviewControls = controls,
            onClose = close,
            onRefresh = controller::loadLiveOrganize,
            onUpdateSettings = controller::updateLiveViewSettings,
            onToggleCategory = controller::toggleLiveCategoryHidden,
            onBulkSetHidden = controller::bulkSetLiveCategoriesHidden,
            onRenameCategory = controller::renameLiveCategory,
            onPreviewLineup = { id, sensitivity, preserve -> controller.previewLiveLineup(id, sensitivity, preserve) },
            onApplyLineup = { id, sensitivity, preserve -> controller.applyLiveLineup(id, sensitivity, preserve) },
            onCreateCustomCategory = { name, saved -> controller.createLiveCustomCategory(name, onSaved = saved) },
            onDeleteCustomCategory = controller::deleteLiveCustomCategory,
            onStartHealthCheck = { controller.startLiveHealthCheck() },
            onRefreshHealthCheck = controller::askForLiveHealth,
            onPollHealthCheck = controller::pollLiveHealth,
            onRunEpgHeal = controller::runLiveEpgHeal,
            onPinEpg = controller::pinLiveEpg,
            onStartHealthCheckScoped = { scope -> controller.startLiveHealthCheck(scope = scope) },
            onCancelHealthCheck = controller::cancelLiveHealthCheck,
        )
    }
    LineupReviewPanel(review, controls, television, controller::lineupReview)
}
