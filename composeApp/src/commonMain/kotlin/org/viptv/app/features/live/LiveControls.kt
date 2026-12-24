package org.viptv.app.features.live

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable

internal class LiveControls(
    val visible: List<LiveChannel>,
    val draft: LiveSearchDraft?,
    val groupChoices: Map<String, String>,
    val chosenGroup: String?,
    val chooseGroup: (String?) -> Unit,
    val favourites: (() -> Unit)?,
    val reset: () -> Unit,
    val chooseSource: ((String?) -> Unit)?,
    val recentOnly: Boolean,
)

@Composable
internal fun rememberLiveControls(channels: List<LiveChannel>, groupLabels: Map<String, String>, categories: List<String>,
    groupChanged: ((String?) -> Unit)?, group: String?, favoritesOnly: Boolean, favoritesFilter: (() -> Unit)?,
    selectedSource: String?, sourceChanged: ((String?) -> Unit)?, spread: LiveSpread,
    search: String, searchChanged: ((String) -> Unit)?,
    recent: List<String>, recentChannels: List<LiveChannel>, recentWanted: () -> Unit,
    startOver: Boolean = false): LiveControls {
    var category by rememberLiveCategory(groupChanged != null, group, selectedSource)
    var recentOnly by rememberSaveable(stateSaver = Saver<Boolean, Boolean>({ it }, { it && !startOver })) { mutableStateOf(false) }
    val chooseSource: ((String?) -> Unit)? = sourceChanged?.let { change -> { id -> category = AllGroups; recentOnly = false; change(id) } }
    val groups = liveCategoryChips(if (groupLabels.isNotEmpty()) groupLabels else categories.distinct().associateWith { it }, category, channels)
    val activeCategory = if (groupChanged != null) category else category.takeIf { it == AllGroups || it in groups } ?: AllGroups
    val draft = searchChanged?.let { rememberLiveSearchDraft(search, it) }
    val filtered = channels.filter { (!favoritesOnly || it.favorite) && (groupChanged != null || activeCategory == AllGroups || (it.groupId ?: it.category) == activeCategory) && draft?.matches(it) != false }
    val visible = if (recentOnly) recent.mapNotNull { id -> filtered.find { it.id == id } ?: recentChannels.find { channel -> channel.id == id &&
        (selectedSource == null || channel.connectionId == selectedSource) && (!favoritesOnly || channel.favorite) &&
        channel.card.title.contains(search.trim(), ignoreCase = true) && draft?.matches(channel) != false } } else filtered
    LaunchedEffect(recentOnly, recent) { if (recentOnly) recentWanted() }
    val reset: () -> Unit = { if (favoritesOnly || activeCategory != AllGroups) groupChanged?.invoke(null); category = AllGroups }
    val chooseGroup: (String?) -> Unit = { id ->
        when (id) {
            LiveRecentGroup -> { recentOnly = true; reset() }
            null -> { recentOnly = false; reset() }
            else -> { recentOnly = false; category = id; groupChanged?.invoke(id) }
        }
    }
    val favourites = favoritesFilter?.takeUnless { spread.showsChannelRows() }?.let { filter -> { recentOnly = false; filter() } }
    return LiveControls(visible, draft, mapOf(LiveRecentGroup to "Recent") + groups,
        if (recentOnly) LiveRecentGroup else activeCategory.takeUnless { it == AllGroups }, chooseGroup, favourites,
        { recentOnly = false; reset() }, chooseSource, recentOnly)
}
