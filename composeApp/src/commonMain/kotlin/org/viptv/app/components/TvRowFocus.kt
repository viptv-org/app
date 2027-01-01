package org.viptv.app.components

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged

private class SavedTvRowFocus {
    var key: String? by mutableStateOf(null)
    var index: Int by mutableIntStateOf(0)
}

private val SavedTvRowFocusSaver = listSaver<SavedTvRowFocus, String>(
    save = { saved -> listOf(saved.key.orEmpty(), saved.index.toString()) },
    restore = { values -> SavedTvRowFocus().apply { key = values[0].takeIf(String::isNotEmpty); index = values[1].toInt() } },
)

@Stable
internal class TvRowFocus(
    private val anchor: State<Int>,
    private val active: State<Boolean>,
    val modifier: Modifier,
    private val resume: FocusRequester,
    private val slots: MutableMap<Int, FocusRequester>?,
    private val record: (String, Int) -> Unit,
) {
    val resumeIndex: Int get() = anchor.value
    val inRow: Boolean get() = active.value

    // Home has its own entry requester. Resolve it at the row boundary so
    // horizontal presses never need to move modifiers between cards.
    @Composable
    fun item(index: Int): Modifier {
        if (slots != null) {
            val requester = remember { FocusRequester() }
            DisposableEffect(slots, index) {
                slots[index] = requester
                onDispose { if (slots[index] === requester) slots.remove(index) }
            }
            return Modifier.focusRequester(requester)
        }
        val target by remember(anchor, index) { derivedStateOf { anchor.value == index } }
        return if (target) Modifier.focusRequester(resume) else Modifier
    }

    fun focused(key: String, index: Int) = record(key, index)

    fun requestAnchor(): Boolean {
        val target = if (slots != null) slots[resumeIndex] else resume
        return target?.requestPlacedFocus() == true
    }

    suspend fun land(key: String, index: Int) {
        record(key, index)
        withFrameNanos { }
        repeat(30) {
            withFrameNanos { }
            if (requestAnchor()) return
        }
    }
}

@Composable
internal fun rememberTvRowFocus(saveKey: Any?, items: List<String>, empty: Boolean = false, entry: FocusRequester? = null): TvRowFocus {
    val saved = rememberSaveable(saveKey, saver = SavedTvRowFocusSaver) { SavedTvRowFocus() }
    var liveKey by remember(saveKey) { mutableStateOf<String?>(null) }
    val slots = if (entry != null) remember(saveKey) { mutableMapOf<Int, FocusRequester>() } else null
    val resume = remember(saveKey) { FocusRequester() }
    val current = rememberUpdatedState(items)
    val active = remember(saveKey) { derivedStateOf { liveKey != null } }
    val anchor = remember(saved, items) {
        derivedStateOf {
            val i = saved.index
            if (i in items.indices && items[i] == saved.key) i
            else items.indexOf(saved.key).takeIf { it >= 0 } ?: i.coerceIn(0, items.lastIndex.coerceAtLeast(0))
        }
    }
    val group = if (entry != null && slots != null) {
        Modifier.focusRequester(entry).focusProperties {
            onEnter = {
                if (saved.key != null) slots[anchor.value]?.requestPlacedFocus()
            }
        }.focusRestorer()
    } else {
        val hasAnchor by remember(saved) { derivedStateOf { saved.key != null } }
        Modifier.focusRestorer(if (hasAnchor) resume else FocusRequester.Default)
    }
    val focus = TvRowFocus(
        anchor = anchor,
        active = active,
        modifier = group.focusGroup()
            .onFocusChanged { if (!it.hasFocus && liveKey?.let { key -> key in current.value } == true) liveKey = null },
        resume = resume,
        slots = slots,
        record = { key, index -> saved.key = key; saved.index = index; liveKey = key },
    )
    LaunchedEffect(items, empty) {
        val lost = liveKey ?: return@LaunchedEffect
        if (empty || items.isEmpty() || lost in items) return@LaunchedEffect
        liveKey = null
        repeat(30) {
            withFrameNanos { }
            if (focus.requestAnchor()) return@LaunchedEffect
        }
    }
    return focus
}
