package org.viptv.app.features.live

import androidx.compose.runtime.*

@Composable
internal fun rememberLiveCategory(serverFiltered: Boolean, group: String?, selectedSource: String?): MutableState<String> {
    val category = remember { mutableStateOf(if (serverFiltered) group ?: AllGroups else AllGroups) }
    LaunchedEffect(serverFiltered, group, selectedSource) {
        category.value = if (serverFiltered) group ?: AllGroups else AllGroups
    }
    return category
}

internal fun liveCategoryChips(groups: Map<String, String>, category: String, channels: List<LiveChannel>): Map<String, String> {
    if (category == AllGroups || category in groups) return groups
    val label = channels.firstOrNull { it.groupId == category }?.category ?: return groups
    return groups + (category to label)
}
