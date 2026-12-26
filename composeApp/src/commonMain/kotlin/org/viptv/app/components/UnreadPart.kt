package org.viptv.app.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.features.settings.TvSettingsRow
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.PartRead
import org.viptv.app.state.askForAccountAccess
import org.viptv.app.state.askForProfileConfiguration
import org.viptv.app.state.unreadProfileAccess
import org.viptv.app.state.unreadSourceAccess
import org.viptv.app.theme.Palette

internal const val ACCESS_UNREAD = "Could not load what you can change here."
private const val PART_LOADING = "Loading…"

@Immutable
class UnreadPart(val read: PartRead, private val message: String, private val ask: () -> Unit) {
    val failed get() = read == PartRead.Failed
    val asking get() = read == PartRead.ReadingAgain
    val asked get() = read != PartRead.Reading
    val note get() = if (asked) message else PART_LOADING
    val retry: () -> Unit = { if (failed) ask() }
}

@Immutable
internal class UnreadAccess(val sources: UnreadPart? = null, val addons: UnreadPart? = null)

internal val LocalUnreadAccess = compositionLocalOf { UnreadAccess() }

@Composable
internal fun rememberUnreadAccess(state: ApplicationState, controller: ApplicationController): UnreadAccess {
    val session = state.unreadSourceAccess
    val profile = state.unreadProfileAccess
    return remember(controller, session, profile) {
        UnreadAccess(
            sources = session?.let { UnreadPart(it, ACCESS_UNREAD, controller::askForAccountAccess) },
            addons = listOfNotNull(session, profile).maxOrNull()?.let { read ->
                UnreadPart(read, ACCESS_UNREAD) {
                    if (session != null) controller.askForAccountAccess()
                    if (profile != null) controller.askForProfileConfiguration()
                }
            },
        )
    }
}

@Composable
internal fun UnreadPartLine(part: UnreadPart, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(part.note, Modifier.weight(1f, fill = false), fontSize = 13.sp, lineHeight = 19.sp, color = Palette.secondary)
        if (part.asked) TextButton(part.retry, enabled = part.failed) { FormSaveLabel(part.asking, LOAD_RETRY, PART_LOADING) }
    }
}

@Composable
internal fun TvUnreadPart(part: UnreadPart?, scale: Float, modifier: Modifier = Modifier, requester: FocusRequester = remember { FocusRequester() },
    left: FocusRequester? = null, land: suspend () -> Unit) {
    val standIn = rememberTvStandIn(retryState(part?.failed == true, part?.asking == true), placeholder = requester, failure = requester, land = land)
    if (part == null) return
    if (part.asked) Box(modifier.then(standIn.watch())) {
        TvSettingsRow(if (part.asking) PART_LOADING else part.note, scale = scale, value = LOAD_RETRY, requester = requester, left = left,
            pending = part.asking, activate = part.retry)
    } else Text(part.note, modifier, color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
}
