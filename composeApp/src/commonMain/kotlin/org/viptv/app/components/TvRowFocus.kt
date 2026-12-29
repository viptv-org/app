package org.viptv.app.components

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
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
    private val record: (String, Int) -> Unit,
) {
    val resumeIndex: Int get() = anchor.value
    val inRow: Boolean get() = active.value

    // Only the two cards crossing the anchor need new focus modifiers.
    @Composable
    fun item(index: Int, external: FocusRequester? = null): Modifier {
        val target by remember(anchor, index) { derivedStateOf { anchor.value == index } }
        if (!target) return Modifier
        val entry = if (external != null) Modifier.focusRequester(external) else Modifier
        return entry.focusRequester(resume)
    }

    fun focused(key: String, index: Int) = record(key, index)

    suspend fun land(key: String, index: Int) {
        record(key, index)
        withFrameNanos { }
        repeat(30) {
            withFrameNanos { }
            if (resume.requestPlacedFocus()) return
        }
    }
}

@Composable
internal fun rememberTvRowFocus(saveKey: Any?, items: List<String>, empty: Boolean = false): TvRowFocus {
    val saved = rememberSaveable(saveKey, saver = SavedTvRowFocusSaver) { SavedTvRowFocus() }
    var liveKey by remember(saveKey) { mutableStateOf<String?>(null) }
    val resume = remember(saveKey) { FocusRequester() }
    val current = rememberUpdatedState(items)
    LaunchedEffect(items, empty) {
        val lost = liveKey ?: return@LaunchedEffect
        if (empty || items.isEmpty() || lost in items) return@LaunchedEffect
        liveKey = null
        repeat(30) {
            withFrameNanos { }
            if (resume.requestPlacedFocus()) return@LaunchedEffect
        }
    }
    val active = remember(saveKey) { derivedStateOf { liveKey != null } }
    val hasAnchor by remember(saved) { derivedStateOf { saved.key != null } }
    val anchor = remember(saved, items) {
        derivedStateOf {
            val i = saved.index
            if (i in items.indices && items[i] == saved.key) i
            else items.indexOf(saved.key).takeIf { it >= 0 } ?: i.coerceIn(0, items.lastIndex.coerceAtLeast(0))
        }
    }
    return TvRowFocus(
        anchor = anchor,
        active = active,
        modifier = Modifier.focusRestorer(if (hasAnchor) resume else FocusRequester.Default).focusGroup()
            .onFocusChanged { if (!it.hasFocus && liveKey?.let { key -> key in current.value } == true) liveKey = null },
        resume = resume,
        record = { key, index -> saved.key = key; saved.index = index; liveKey = key },
    )
}
