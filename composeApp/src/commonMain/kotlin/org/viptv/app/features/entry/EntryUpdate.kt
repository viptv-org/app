package org.viptv.app.features.entry

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.TextButton
import org.viptv.app.components.TvAction
import org.viptv.app.theme.Palette
import org.viptv.app.updates.*

internal fun entryUpdateLine(state: AppUpdateState): String? =
    updateStatusLabel(state.status).takeIf { state.asked && state.status != UpdateStatus.Unchecked || state.status.promptFeed != null }

@Composable
internal fun EntryUpdate(modifier: Modifier = Modifier) {
    val updater = LocalAppUpdater.current?.takeIf { it.hasFeed } ?: return
    val state by updater.state.collectAsState()
    Column(modifier.fillMaxWidth().testTag("entry-update"), horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton(updater::settingsAction, enabled = state.status != UpdateStatus.Checking) {
            Text(updateActionLabel(state.status), color = if (updateActionProminent(state.status)) Palette.accent else Palette.secondary)
        }
        // Drawn empty too: the control must not move when the answer arrives.
        Text(entryUpdateLine(state).orEmpty(), color = Palette.secondary, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun TvEntryActions(scale: Float, modifier: Modifier = Modifier, update: Boolean = true, centred: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {}) {
    val updater = LocalAppUpdater.current?.takeIf { update && it.hasFeed }
    val state = updater?.state?.collectAsState()?.value
    Column(modifier, horizontalAlignment = if (centred) Alignment.CenterHorizontally else Alignment.Start, verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp * scale)) {
            actions()
            if (updater != null && state != null) TvAction(Modifier.widthIn(min = 360.dp * scale).heightIn(min = 72.dp * scale).testTag("entry-update"), scale,
                activate = updater::settingsAction) {
                Text(updateActionLabel(state.status), color = it, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
            }
        }
        if (state != null) Text(entryUpdateLine(state).orEmpty(), Modifier.padding(horizontal = if (centred) 96.dp * scale else 0.dp).padding(bottom = 20.dp * scale),
            color = Palette.body, fontSize = (24 * scale).sp, lineHeight = (32 * scale).sp, textAlign = if (centred) TextAlign.Center else TextAlign.Start)
    }
}
