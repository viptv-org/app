package org.viptv.app.features.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Search
import com.composables.icons.lucide.X
import org.viptv.app.theme.Palette
import org.viptv.app.components.IconButton
import org.viptv.app.components.SearchTextField

internal const val SEARCH_PLACEHOLDER = "Search movies and series"

@Composable
internal fun SearchField(term: String, query: (String) -> Unit, modifier: Modifier = Modifier,
    placeholder: String = SEARCH_PLACEHOLDER, label: String = "Search", autoFocus: Boolean = true,
    systemSearch: Long? = null, onSubmit: (() -> Unit)? = null) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val fromSystem = systemSearch != null && systemSearch != 0L
    if (autoFocus) LaunchedEffect(Unit) { withFrameNanos { }; if (!fromSystem) runCatching { focus.requestFocus() } }
    if (fromSystem) LaunchedEffect(systemSearch) {
        withFrameNanos { }
        if (term.isEmpty()) { runCatching { focus.requestFocus() }; keyboard?.show() }
        else { focusManager.clearFocus(force = true); keyboard?.hide() }
    }
    SearchTextField(term, query, systemSearch, modifier = modifier.fillMaxWidth().height(44.dp).then(if (autoFocus) Modifier.focusRequester(focus) else Modifier), label = label,
        textStyle = LocalTextStyle.current.merge(TextStyle(color = Palette.text, fontSize = 16.sp)), cursorBrush = SolidColor(Palette.accent),
        keyboardOptions = if (onSubmit != null) KeyboardOptions(imeAction = ImeAction.Search) else KeyboardOptions.Default,
        keyboardActions = if (onSubmit != null) KeyboardActions(onSearch = { onSubmit() }, onDone = { onSubmit() }) else KeyboardActions.Default,
        decorationBox = { input ->
            Row(Modifier.fillMaxSize().background(Palette.raised, RoundedCornerShape(12.dp)).padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Lucide.Search, label, Modifier.size(18.dp), tint = Palette.text)
                Box(Modifier.weight(1f)) {
                    if (term.isEmpty()) Text(placeholder, fontSize = 14.sp, color = Palette.secondary)
                    input()
                }
                IconButton(onClick = { query("") }, modifier = Modifier.size(44.dp), enabled = term.isNotEmpty()) {
                    Icon(Lucide.X, "Clear search", Modifier.size(18.dp), tint = Palette.secondary)
                }
            }
        })
}
