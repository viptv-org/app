package org.viptv.app.features.live

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.SlidersHorizontal
import org.viptv.app.components.ActionChip
import org.viptv.app.components.FilterBar
import org.viptv.app.components.LocalFilterChipUp
import org.viptv.app.components.SearchableSelect
import org.viptv.app.components.SelectOption
import org.viptv.app.components.ToggleSelect

internal const val AllGroups = "All"
internal const val AllSources = "All sources"

// The controller keeps the group and the favourites filter mutually exclusive, so the toggle's off state is the group reset.
@Composable
internal fun LiveFilters(groups: Map<String, String>, group: String?, chooseGroup: (String?) -> Unit,
    favoritesOnly: Boolean, favorites: (() -> Unit)?, reset: () -> Unit,
    sources: Map<String, String> = emptyMap(), selectedSource: String? = null, sourceChanged: ((String?) -> Unit)? = null,
    organize: (() -> Unit)? = null,
    modifier: Modifier = Modifier, gutter: Dp = 0.dp, bleed: Boolean = true, entry: FocusRequester? = null,
    down: FocusRequester? = null, up: FocusRequester? = null, left: FocusRequester? = null, groupUp: FocusRequester? = null) {
    val groupOptions = remember(groups) { groups.map { (id, label) -> SelectOption(id, label) } }
    val sourceOptions = remember(sources) { sources.map { (id, name) -> SelectOption(id, name) } }
    val hasSource = sourceChanged != null && sourceOptions.size > 1
    FilterBar(modifier, gutter, bleed, clear = if (group != null || favoritesOnly) ({ reset() }) else null, down = down, up = up) {
        if (groupOptions.isNotEmpty()) item(key = "group") {
            CompositionLocalProvider(LocalFilterChipUp provides (groupUp ?: up)) {
                SearchableSelect("Group", groupOptions, listOfNotNull(group), { chooseGroup(it.firstOrNull()) },
                    anyLabel = AllGroups, anyTrailing = groups.keys.count { it != LiveRecentGroup }.toString(), searchPlaceholder = "Search groups", chipFocus = entry, left = left)
            }
        }
        if (hasSource) item(key = "source") {
            SearchableSelect("Source", sourceOptions, listOfNotNull(selectedSource),
                { ids -> sourceChanged(ids.firstOrNull()) }, anyLabel = AllSources,
                anyTrailing = sources.size.toString(), placeholder = AllSources, searchPlaceholder = "Search sources",
                highlighted = false, chipFocus = entry.takeIf { groupOptions.isEmpty() })
        }
        if (favorites != null) item(key = "favorites") {
            ToggleSelect("Favourites", favoritesOnly, { on -> if (on) favorites?.invoke() else reset() },
                chipFocus = entry.takeIf { groupOptions.isEmpty() && !hasSource })
        }
        if (organize != null) item(key = "organize") {
            val organizeFocus = entry.takeIf { groupOptions.isEmpty() && !hasSource && favorites == null }
            ActionChip(
                "Organize",
                Lucide.SlidersHorizontal,
                organize,
                modifier = if (organizeFocus != null) Modifier.focusRequester(organizeFocus) else Modifier,
            )
        }
    }
}
