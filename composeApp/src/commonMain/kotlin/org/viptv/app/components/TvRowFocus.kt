package org.viptv.app.components

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
    val resumeIndex: Int,
    val inRow: Boolean,
    val modifier: Modifier,
    private val resume: FocusRequester,
    private val placeResume: (Int) -> Modifier,
    private val record: (String, Int) -> Unit,
) {
    fun item(index: Int): Modifier = placeResume(index)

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
    val resumeIndex = items.indexOf(saved.key).takeIf { it >= 0 } ?: saved.index.coerceIn(0, items.lastIndex.coerceAtLeast(0))
    return TvRowFocus(
        resumeIndex = resumeIndex,
        inRow = liveKey != null,
        modifier = Modifier.focusRestorer(if (saved.key != null) resume else FocusRequester.Default).focusGroup()
            .onFocusChanged { if (!it.hasFocus && liveKey?.let { key -> key in current.value } == true) liveKey = null },
        resume = resume,
        placeResume = { index -> if (index == resumeIndex) Modifier.focusRequester(resume) else Modifier },
        record = { key, index -> saved.key = key; saved.index = index; liveKey = key },
    )
}
