package org.viptv.app.updates

import androidx.compose.runtime.*
import org.viptv.app.components.ServerMessages
import org.viptv.app.state.ApplicationController

@Composable
internal fun ServerUpdateRequired(controller: ApplicationController, television: Boolean) {
    val required = controller.state.collectAsState().value.updateRequired
    if (!required || !controller.updateRequiredNoticeAllowed()) return
    val updater = LocalAppUpdater.current
    val update = appUpdateAction(updater)
    val status = updater?.state?.collectAsState()?.value?.status
    var pressed by remember { mutableStateOf(false) }
    val answered = status?.takeIf { pressed }
    val takesOver = answered != null && (answered.promptFeed != null || showUpdatingScreen(answered))
    LaunchedEffect(takesOver) { if (takesOver) controller.dismissUpdateRequired() }
    if (takesOver) return
    val checking = answered == UpdateStatus.Checking
    AppUpdateRequiredNotice(television,
        update = update?.takeUnless { checking }?.let { act -> {
            if (updater == null) controller.dismissUpdateRequired() else pressed = true
            act()
        } },
        dismiss = {
            if (checking) updater?.later()
            controller.dismissUpdateRequired()
        },
        body = when {
            answered == null -> ServerMessages.UPDATE_APP
            answered == UpdateStatus.UpToDate -> "No newer version of VIPTV is available yet. Try again later."
            checking || answered == UpdateStatus.NoServer || answered is UpdateStatus.Failed -> updateStatusLabel(answered)
            else -> ServerMessages.UPDATE_APP
        },
        action = if (answered == UpdateStatus.UpToDate || answered is UpdateStatus.Failed) "Try again" else "Update")
}
