package org.viptv.app.features.live

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.FormFailure
import org.viptv.app.components.AccessibleIconButton
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.AppTextField
import org.viptv.app.components.Button
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import org.viptv.app.components.OutlinedButton
import org.viptv.app.components.SearchableSelect
import org.viptv.app.components.SegmentedControl
import org.viptv.app.components.SelectOption
import org.viptv.app.components.Switch
import org.viptv.app.components.TextButton
import org.viptv.app.components.UnreadPart
import org.viptv.app.components.UnreadPartLine
import org.viptv.app.components.closesOnBack
import org.viptv.app.components.frameDelay
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pointerSelectable
import org.viptv.app.connection.*
import org.viptv.app.state.LiveOrganizeState
import org.viptv.app.state.PartRead
import org.viptv.app.components.FormSaveLabel
import org.viptv.app.components.rememberFormSave
import org.viptv.app.state.liveCategoryCreateTarget
import org.viptv.app.state.liveCategoryRenameTarget
import org.viptv.app.theme.Palette

private enum class OrganizeTab(val label: String) {
    Categories("Categories"),
    Lineup("Rebuild Lineup"),
    Tools("Health & EPG"),
}

private enum class CategoryVisibilityFilter(val label: String) {
    All("All"),
    Visible("Visible"),
    Hidden("Hidden"),
}

internal data class LineupSensitivityOption(val id: String, val label: String, val detail: String)

internal val LiveLineupSensitivities = listOf(
    LineupSensitivityOption("exact", "Exact", "Only exact normalized matches"),
    LineupSensitivityOption("strict", "Strict", "High-confidence name & regional match"),
    LineupSensitivityOption("balanced", "Balanced", "Recommended mix of precision and coverage"),
    LineupSensitivityOption("relaxed", "Relaxed", "Broadest fuzzy matching across providers"),
)

private const val HEALTH_UNREAD = "Could not load stream health."
internal const val HEALTH_NOT_REFRESHED = "Could not refresh stream health."
internal const val HEALTH_REFRESH = "Refresh status"
internal const val HEALTH_REFRESHING = "Refreshing…"

internal fun LiveOrganizeState.unreadHealthPart(ask: () -> Unit) = unreadHealth?.let { UnreadPart(it, HEALTH_UNREAD, ask) }

internal fun filterLiveCategories(
    categories: List<LiveCategoryRuleItem>,
    query: String,
    visibility: String,
    sourceId: String?,
): List<LiveCategoryRuleItem> {
    val needle = query.trim().lowercase()
    return categories.filter { item ->
        val matchesVisibility = when (visibility) {
            "visible" -> !item.hidden
            "hidden" -> item.hidden
            else -> true
        }
        val matchesSource = sourceId == null || item.sourceId == sourceId
        val matchesQuery = needle.isEmpty() ||
            item.name.lowercase().contains(needle) ||
            item.customName?.lowercase()?.contains(needle) == true ||
            item.sourceName.lowercase().contains(needle)
        matchesVisibility && matchesSource && matchesQuery
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LiveOrganizeScreen(
    state: LiveOrganizeState,
    onClose: () -> Unit,
    onRefresh: () -> Unit,
    onUpdateSettings: (LiveViewSettings) -> Unit,
    onToggleCategory: (sourceId: String, categoryId: String, hidden: Boolean) -> Unit,
    onBulkSetHidden: (List<LiveCategoryRuleItem>, Boolean) -> Unit,
    onRenameCategory: (sourceId: String, categoryId: String, customName: String?, saved: () -> Unit) -> Unit,
    onPreviewLineup: (lineupId: String, sensitivity: String, preserveExisting: Boolean) -> Unit,
    onApplyLineup: (lineupId: String, sensitivity: String, preserveExisting: Boolean) -> Unit,
    onCreateCustomCategory: (name: String, saved: () -> Unit) -> Unit,
    onDeleteCustomCategory: (Long) -> Unit,
    onStartHealthCheck: () -> Unit,
    onRefreshHealthCheck: () -> Unit,
    onPollHealthCheck: () -> Unit,
    onRunEpgHeal: (Boolean) -> Unit,
    onPinEpg: (channelId: String, epgId: String?) -> Unit,
    onStartHealthCheckScoped: ((String?) -> Unit)? = null,
    onCancelHealthCheck: (() -> Unit)? = null,
    reviewControls: ReviewControls? = null,
) {
    var tab by remember { mutableStateOf(OrganizeTab.Categories) }
    var search by remember { mutableStateOf("") }
    var visibility by remember { mutableStateOf(CategoryVisibilityFilter.All) }
    var selectedProvider by remember { mutableStateOf<String?>(null) }
    var renamingKey by remember { mutableStateOf<String?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var newCategoryName by remember { mutableStateOf("") }

    var selectedPresetId by remember(state.settings.activeLineupId, state.presets) {
        mutableStateOf(state.settings.activeLineupId ?: state.presets.firstOrNull()?.id.orEmpty())
    }
    var sensitivity by remember { mutableStateOf("balanced") }
    var preserveExisting by remember { mutableStateOf(false) }

    var pinChannelId by remember { mutableStateOf("") }
    var pinEpgId by remember { mutableStateOf("") }
    var healthScope by remember(state.settings.mode, state.settings.activeLineupId) {
        mutableStateOf(if (state.settings.mode == "lineup" && !state.settings.activeLineupId.isNullOrBlank()) "lineup" else "all")
    }

    val checking = state.healthStatus?.running == true
    LaunchedEffect(checking) {
        while (checking) {
            frameDelay(2_000)
            onPollHealthCheck()
        }
    }

    val providers = remember(state.categories) {
        state.categories
            .associate { it.sourceId to it.sourceName }
            .entries
            .map { SelectOption(it.key, it.value) }
    }
    val visibilityKey = when (visibility) {
        CategoryVisibilityFilter.All -> "all"
        CategoryVisibilityFilter.Visible -> "visible"
        CategoryVisibilityFilter.Hidden -> "hidden"
    }
    val filteredCategories = remember(state.categories, search, visibilityKey, selectedProvider) {
        filterLiveCategories(state.categories, search, visibilityKey, selectedProvider)
    }
    val visibleCount = remember(state.categories) { state.categories.count { !it.hidden } }
    val hiddenCount = remember(state.categories) { state.categories.count { it.hidden } }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Palette.background)
            .closesOnBack(close = onClose),
    ) {
        val phone = maxWidth < 640.dp
        val gutter = if (phone) 16.dp else 40.dp
        Column(Modifier.fillMaxSize()) {
            // Top bar
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = gutter, vertical = if (phone) 12.dp else 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AccessibleIconButton(Lucide.ArrowLeft, "Back to Live TV", onClose, tint = Palette.text)
                Column(Modifier.weight(1f)) {
                    Text("Live TV Organizer", fontSize = if (phone) 20.sp else 24.sp, fontWeight = FontWeight.Bold, color = Palette.text)
                    Text(
                        when (state.settings.mode) {
                            "lineup" -> "Active mode: Rebuilt lineup" + (liveLineupDisplayName(state.settings.activeLineupId, state.presets)?.let { " · $it" } ?: "")
                            "combined" -> "Active mode: Combined sources"
                            else -> "Active mode: Raw categories" + if (hiddenCount > 0) " · $hiddenCount hidden" else ""
                        },
                        fontSize = 13.sp,
                        color = Palette.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                AccessibleIconButton(Lucide.RefreshCw, "Refresh organizer", onRefresh, enabled = !state.busy, tint = Palette.secondary)
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.accent)

            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = gutter, end = gutter, top = 8.dp, bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                state.error?.let { message ->
                    item(key = "error") {
                        StatusBanner(message, isError = true)
                    }
                }
                state.notice?.let { message ->
                    item(key = "notice") {
                        StatusBanner(message, isError = false)
                    }
                }

                // Mode Switcher
                item(key = "mode-switcher") {
                    ModeSwitcherCard(
                        settings = state.settings,
                        busy = state.busy,
                        phone = phone,
                        onSelectMode = { mode ->
                            if (mode == "lineup" && state.settings.activeLineupId == null) {
                                tab = OrganizeTab.Lineup
                            }
                            onUpdateSettings(state.settings.copy(mode = mode))
                        },
                        onToggleCombineSources = { enabled ->
                            onUpdateSettings(state.settings.copy(combineSources = enabled))
                        },
                        onToggleAutoEpgHeal = { enabled ->
                            onUpdateSettings(state.settings.copy(autoEpgHeal = enabled))
                        },
                    )
                }

                // Section Tabs
                item(key = "tabs") {
                    SegmentedControl(
                        labels = OrganizeTab.entries.map { it.label },
                        selected = tab.ordinal,
                        entry = reviewControls?.section,
                        select = { index -> tab = OrganizeTab.entries[index] },
                    )
                }

                when (tab) {
                    OrganizeTab.Categories -> {
                        item(key = "cat-controls") {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = Palette.surface,
                            ) {
                                Column(
                                    Modifier.fillMaxWidth().padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    AppTextField(
                                        value = search,
                                        onValueChange = { search = it.take(128) },
                                        modifier = Modifier.fillMaxWidth(),
                                        label = "Search categories",
                                        placeholder = "Search by category or provider name",
                                        leadingIcon = { Icon(Lucide.Search, null, Modifier.size(16.dp), tint = Palette.tertiary) },
                                        trailingIcon = if (search.isNotEmpty()) {
                                            { AccessibleIconButton(Lucide.X, "Clear search", { search = "" }, iconSize = 16.dp, tint = Palette.secondary, wash = null) }
                                        } else null,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        CategoryVisibilityFilter.entries.forEach { option ->
                                            val count = when (option) {
                                                CategoryVisibilityFilter.All -> state.categories.size
                                                CategoryVisibilityFilter.Visible -> visibleCount
                                                CategoryVisibilityFilter.Hidden -> hiddenCount
                                            }
                                            OrganizePill(
                                                label = "${option.label} ($count)",
                                                selected = visibility == option,
                                                onClick = { visibility = option },
                                            )
                                        }
                                        if (providers.size > 1) {
                                            SearchableSelect(
                                                title = "Provider",
                                                options = providers,
                                                selected = listOfNotNull(selectedProvider),
                                                onChange = { ids -> selectedProvider = ids.firstOrNull() },
                                                anyLabel = "All providers",
                                                searchPlaceholder = "Search providers",
                                            )
                                        }
                                    }
                                    if (filteredCategories.isNotEmpty()) {
                                        val hideable = filteredCategories.filterNot { it.hidden }
                                        val showable = filteredCategories.filter { it.hidden }
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                            itemVerticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                "Showing ${filteredCategories.size} of ${state.categories.size}",
                                                fontSize = 13.sp,
                                                color = Palette.secondary,
                                                modifier = Modifier.padding(end = 6.dp),
                                            )
                                            OutlinedButton(
                                                onClick = { onBulkSetHidden(hideable, true) },
                                                enabled = !state.busy && hideable.isNotEmpty(),
                                                shape = RoundedCornerShape(10.dp),
                                            ) {
                                                Icon(Lucide.EyeOff, null, Modifier.size(15.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Hide matching")
                                            }
                                            OutlinedButton(
                                                onClick = { onBulkSetHidden(showable, false) },
                                                enabled = !state.busy && showable.isNotEmpty(),
                                                shape = RoundedCornerShape(10.dp),
                                            ) {
                                                Icon(Lucide.Eye, null, Modifier.size(15.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Show matching")
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (filteredCategories.isEmpty()) {
                            item(key = "cat-empty") {
                                Surface(shape = RoundedCornerShape(14.dp), color = Palette.surface) {
                                    Text(
                                        if (state.categories.isEmpty()) "No provider categories synced yet."
                                        else "No categories match the current search.",
                                        Modifier.fillMaxWidth().padding(20.dp),
                                        color = Palette.secondary,
                                        fontSize = 14.sp,
                                    )
                                }
                            }
                        } else {
                            items(filteredCategories, key = { "cat:${it.key}" }) { item ->
                                CategoryRuleCard(
                                    item = item,
                                    busy = state.busy,
                                    renaming = renamingKey == item.key,
                                    renameDraft = if (renamingKey == item.key) renameDraft else "",
                                    onRenameDraftChange = { renameDraft = it.take(80) },
                                    onStartRename = {
                                        renamingKey = item.key
                                        renameDraft = item.customName ?: item.name
                                    },
                                    onCancelRename = { renamingKey = null },
                                    onSaveRename = {
                                        val nextName = renameDraft.trim().takeUnless { it == item.name }
                                        onRenameCategory(item.sourceId, item.categoryId, nextName) { renamingKey = null }
                                    },
                                    onToggleHidden = { hidden -> onToggleCategory(item.sourceId, item.categoryId, hidden) },
                                )
                            }
                        }

                        // Custom Categories subsection
                        item(key = "custom-categories") {
                            CustomCategoriesCard(
                                categories = state.customCategories,
                                draftName = newCategoryName,
                                onDraftNameChange = { newCategoryName = it.take(64) },
                                busy = state.busy,
                                onCreate = {
                                    val name = newCategoryName.trim()
                                    if (name.isNotEmpty()) onCreateCustomCategory(name) { newCategoryName = "" }
                                },
                                onDelete = onDeleteCustomCategory,
                            )
                        }
                    }

                    OrganizeTab.Lineup -> {
                        if (reviewControls != null && state.review != null && state.review.problem?.refused != true) {
                            item(key = "review-gaps") {
                                ReviewEntry(reviewControls, state, null)
                            }
                        }
                        item(key = "lineup-presets") {
                            Surface(shape = RoundedCornerShape(16.dp), color = Palette.surface) {
                                Column(
                                    Modifier.fillMaxWidth().padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Text("Curated Lineup Presets", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Palette.text)
                                    Text(
                                        "Match channels across all your IPTV providers into a clean real-world guide with automatic multi-source failover.",
                                        fontSize = 13.sp,
                                        color = Palette.secondary,
                                    )
                                    if (state.presets.isEmpty()) {
                                        Text("No lineup presets returned by the server.", fontSize = 13.sp, color = Palette.tertiary)
                                    } else {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            state.presets.forEach { preset ->
                                                val selected = preset.id == selectedPresetId
                                                val active = state.settings.mode == "lineup" && state.settings.activeLineupId == preset.id
                                                LineupPresetCard(
                                                    preset = preset,
                                                    selected = selected,
                                                    active = active,
                                                    onSelect = { selectedPresetId = preset.id },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        item(key = "lineup-options") {
                            Surface(shape = RoundedCornerShape(16.dp), color = Palette.surface) {
                                Column(
                                    Modifier.fillMaxWidth().padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Text("Matching Sensitivity", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Palette.text)
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        LiveLineupSensitivities.forEach { option ->
                                            OrganizePill(
                                                label = option.label,
                                                selected = sensitivity == option.id,
                                                onClick = { sensitivity = option.id },
                                            )
                                        }
                                    }
                                    LiveLineupSensitivities.find { it.id == sensitivity }?.let { chosen ->
                                        Text(chosen.detail, fontSize = 12.sp, color = Palette.secondary)
                                    }
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                            Text("Preserve existing channels", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Palette.text)
                                            Text("Keep existing lineup channels and merge newly matched streams.", fontSize = 12.sp, color = Palette.secondary)
                                        }
                                        Switch(
                                            checked = preserveExisting,
                                            onCheckedChange = { preserveExisting = it },
                                            enabled = !state.busy,
                                        )
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        OutlinedButton(
                                            onClick = { onPreviewLineup(selectedPresetId, sensitivity, preserveExisting) },
                                            enabled = !state.busy && selectedPresetId.isNotBlank(),
                                            shape = RoundedCornerShape(12.dp),
                                        ) {
                                            Icon(Lucide.Search, null, Modifier.size(16.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text("Preview matches")
                                        }
                                        Button(
                                            onClick = { onApplyLineup(selectedPresetId, sensitivity, preserveExisting) },
                                            enabled = !state.busy && selectedPresetId.isNotBlank(),
                                            shape = RoundedCornerShape(12.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = Palette.accent, contentColor = Palette.background),
                                        ) {
                                            Icon(Lucide.Sparkles, null, Modifier.size(16.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text("Apply & Rebuild Lineup", fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }
                        }

                        state.preview?.let { preview ->
                            item(key = "lineup-preview") {
                                LineupPreviewCard(preview, state.presets)
                            }
                        }
                    }

                    OrganizeTab.Tools -> {
                        item(key = "health-check") {
                            val hasLineup = state.settings.mode == "lineup" && !state.settings.activeLineupId.isNullOrBlank()
                            StreamHealthCard(
                                status = state.healthStatus,
                                refreshed = state.refreshedHealth,
                                unread = state.unreadHealthPart(onRefreshHealthCheck),
                                busy = state.busy,
                                hasLineup = hasLineup,
                                selectedScope = healthScope,
                                onSelectScope = { healthScope = it },
                                onStart = {
                                    if (onStartHealthCheckScoped != null) onStartHealthCheckScoped(healthScope)
                                    else onStartHealthCheck()
                                },
                                onCancel = onCancelHealthCheck,
                                onRefresh = onRefreshHealthCheck,
                            )
                        }
                        item(key = "epg-heal") {
                            EpgHealCard(
                                result = state.epgHealResult,
                                busy = state.busy,
                                pinChannelId = pinChannelId,
                                pinEpgId = pinEpgId,
                                onPinChannelIdChange = { pinChannelId = it.take(128) },
                                onPinEpgIdChange = { pinEpgId = it.take(128) },
                                onPreview = { onRunEpgHeal(false) },
                                onHeal = { onRunEpgHeal(true) },
                                onPin = { onPinEpg(pinChannelId, pinEpgId.takeIf { it.isNotBlank() }) },
                                onClearPin = { onPinEpg(pinChannelId, null) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBanner(message: String, isError: Boolean) {
    val fill = if (isError) Palette.danger.copy(alpha = 0.14f) else Palette.raised
    val ink = if (isError) Palette.danger else Palette.body
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(fill)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(if (isError) Lucide.CircleAlert else Lucide.CircleCheck, null, Modifier.size(16.dp), tint = ink)
        Text(message, fontSize = 13.sp, color = ink, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModeSwitcherCard(
    settings: LiveViewSettings,
    busy: Boolean,
    phone: Boolean,
    onSelectMode: (String) -> Unit,
    onToggleCombineSources: (Boolean) -> Unit,
    onToggleAutoEpgHeal: (Boolean) -> Unit,
) {
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.surface) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Live TV Mode", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Palette.text)
            val modes = listOf(
                Triple("raw", "Raw categories", "Displays your providers' raw categories directly, with hide/show & adult filtering."),
                Triple("combined", "Combined", "Merges channels across all enabled playlists automatically."),
                Triple("lineup", "Rebuilt lineup", "Mirrors a curated real-world channel lineup with multi-source automatic failover."),
            )
            if (phone) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    modes.forEach { (id, title, subtitle) ->
                        ModeOptionTile(title, subtitle, settings.mode == id, !busy, Modifier.fillMaxWidth()) { onSelectMode(id) }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    modes.forEach { (id, title, subtitle) ->
                        ModeOptionTile(title, subtitle, settings.mode == id, !busy, Modifier.weight(1f)) { onSelectMode(id) }
                    }
                }
            }
            HorizontalDivider(color = Palette.raised)
            ToggleSettingRow(
                title = "Combine all sources in Raw mode",
                subtitle = "Browse channels from every enabled provider together without switching sources.",
                checked = settings.combineSources,
                enabled = !busy,
                onCheckedChange = onToggleCombineSources,
            )
            ToggleSettingRow(
                title = "Auto-heal missing EPG",
                subtitle = "Automatically match missing guide IDs during playlist sync.",
                checked = settings.autoEpgHeal,
                enabled = !busy,
                onCheckedChange = onToggleAutoEpgHeal,
            )
        }
    }
}

@Composable
private fun ModeOptionTile(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val accent = Palette.accent
    val borderColor = if (selected) accent else Palette.surface3
    val fill = if (selected) Palette.raised else Palette.background
    Column(
        modifier
            .clip(shape)
            .background(fill)
            .border(if (selected) 1.5.dp else 1.dp, borderColor, shape)
            .pointerSelectable(selected, enabled = enabled, role = Role.RadioButton, shape = shape, onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (selected) Icon(Lucide.Check, null, Modifier.size(14.dp), tint = accent)
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Palette.text)
        }
        Text(subtitle, fontSize = 12.sp, lineHeight = 16.sp, color = Palette.secondary)
    }
}

@Composable
private fun ToggleSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Palette.text)
            Text(subtitle, fontSize = 12.sp, color = Palette.secondary)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun OrganizePill(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    val fill = if (selected) Palette.text else Palette.raised
    val ink = if (selected) Palette.background else Palette.secondary
    Text(
        label,
        Modifier
            .clip(shape)
            .background(fill)
            .pointerSelectable(selected, role = Role.Tab, shape = shape, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = ink,
        maxLines = 1,
    )
}

@Composable
private fun CategoryRuleCard(
    item: LiveCategoryRuleItem,
    busy: Boolean,
    renaming: Boolean,
    renameDraft: String,
    onRenameDraftChange: (String) -> Unit,
    onStartRename: () -> Unit,
    onCancelRename: () -> Unit,
    onSaveRename: () -> Unit,
    onToggleHidden: (Boolean) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (item.hidden) Palette.surface.copy(alpha = 0.65f) else Palette.surface,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LiveMetaPill(item.sourceName, fill = Palette.raised, ink = Palette.secondary)
                        if (item.isAdult) {
                            LiveMetaPill("18+", fill = Palette.danger.copy(alpha = 0.16f), ink = Palette.danger)
                        }
                        Text("${item.channelCount} ch", fontSize = 12.sp, color = Palette.tertiary)
                    }
                    Text(
                        item.displayName,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (item.hidden) Palette.tertiary else Palette.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!item.customName.isNullOrBlank() && item.customName != item.name) {
                        Text("Original: ${item.name}", fontSize = 11.sp, color = Palette.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                AccessibleIconButton(Lucide.Pencil, "Rename ${item.displayName}", onStartRename, enabled = !busy, iconSize = 16.dp, tint = Palette.secondary, wash = null)
                Switch(
                    checked = !item.hidden,
                    onCheckedChange = { enabled -> onToggleHidden(!enabled) },
                    enabled = !busy,
                )
            }
            if (renaming) {
                val form = rememberFormSave(liveCategoryRenameTarget(item.sourceId, item.categoryId))
                val blocked = busy || form.pending
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AppTextField(
                        value = renameDraft,
                        onValueChange = onRenameDraftChange,
                        modifier = Modifier.weight(1f),
                        label = "Custom name",
                        placeholder = item.name,
                        enabled = !blocked,
                    )
                    TextButton(onClick = { form.sent(); onSaveRename() }, enabled = !blocked) { FormSaveLabel(form.pending, "Save") }
                    TextButton(onClick = onCancelRename, enabled = !blocked) { Text("Cancel") }
                }
                FormFailure(form.failure, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun CustomCategoriesCard(
    categories: List<LiveCustomCategory>,
    draftName: String,
    onDraftNameChange: (String) -> Unit,
    busy: Boolean,
    onCreate: () -> Unit,
    onDelete: (Long) -> Unit,
) {
    val form = rememberFormSave(liveCategoryCreateTarget)
    val blocked = busy || form.pending
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.surface) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Custom Categories", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Palette.text)
            Text("Group favorite channels into your own custom Live TV categories.", fontSize = 13.sp, color = Palette.secondary)
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AppTextField(
                    value = draftName,
                    onValueChange = onDraftNameChange,
                    modifier = Modifier.weight(1f),
                    label = "New category name",
                    placeholder = "e.g. Weekend Sports",
                    enabled = !blocked,
                )
                Button(
                    onClick = { form.sent(); onCreate() },
                    enabled = !blocked && draftName.isNotBlank(),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    if (!form.pending) {
                        Icon(Lucide.Plus, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                    }
                    FormSaveLabel(form.pending, "Add", "Adding…")
                }
            }
            FormFailure(form.failure, fontSize = 13.sp)
            if (categories.isEmpty()) {
                Text("No custom categories yet.", fontSize = 13.sp, color = Palette.tertiary)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    categories.forEach { category ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Palette.background)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(category.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Palette.text)
                                Text("${category.channelCount} ch", fontSize = 12.sp, color = Palette.secondary)
                            }
                            AccessibleIconButton(
                                Lucide.Trash2,
                                "Delete ${category.name}",
                                { onDelete(category.id) },
                                enabled = !busy,
                                iconSize = 16.dp,
                                wash = null,
                                danger = true,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LineupPresetCard(
    preset: LiveLineupPreset,
    selected: Boolean,
    active: Boolean,
    onSelect: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val accent = Palette.accent
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) Palette.raised else Palette.background)
            .border(if (selected) 1.5.dp else 1.dp, if (selected) accent else Palette.surface3, shape)
            .pointerSelectable(selected, role = Role.RadioButton, shape = shape, onClick = onSelect)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (preset.country.isNotBlank()) {
                    LiveMetaPill(preset.country.uppercase(), fill = Palette.surface3, ink = Palette.text)
                }
                Text(preset.name, Modifier.weight(1f, fill = false).allowsTruncation("lineup preset name beside its status pill"),
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (active) {
                    LiveMetaPill("Active", fill = accent.copy(alpha = 0.2f), ink = accent)
                }
            }
            Text(
                "${preset.channelCount} ch · ${preset.categoryCount} categories",
                fontSize = 12.sp,
                color = Palette.secondary,
            )
            preset.description.ifBlank { null }?.let { summary ->
                Text(summary, fontSize = 12.sp, color = Palette.tertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (selected) Icon(Lucide.Check, null, Modifier.size(18.dp), tint = accent)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LineupPreviewCard(preview: LiveLineupPreview, presets: List<LiveLineupPreset>) {
    val presetName = liveLineupDisplayName(preview.lineupId, presets) ?: preview.lineupId
    val ratio = if (preview.totalLineupChannels > 0L) {
        (preview.matchedChannels.toFloat() / preview.totalLineupChannels.toFloat()).coerceIn(0f, 1f)
    } else 0f
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.surface) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Match Preview · $presetName", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Palette.text)
                Text("${(ratio * 100).toInt()}%", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Palette.accent)
            }
            Text(
                "${preview.matchedChannels} / ${preview.totalLineupChannels} channels · ${preview.matchedStreams} streams matched",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = Palette.body,
            )
            LinearProgressIndicator(
                progress = { ratio },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                color = Palette.accent,
                trackColor = Palette.raised,
            )
            if (preview.categories.isNotEmpty()) {
                Text("Categories", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.secondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    preview.categories.forEach { cat ->
                        LiveMetaPill("${cat.name} · ${cat.matched}/${cat.total}", fill = Palette.raised, ink = Palette.body)
                    }
                }
            }
            if (preview.samples.isNotEmpty()) {
                Text("Sample Matched Channels", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.secondary)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    preview.samples.take(12).forEach { sample ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Palette.background)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (sample.channelNumber > 0L) {
                                    Text("#${sample.channelNumber}", fontSize = 12.sp, color = Palette.secondary, fontWeight = FontWeight.SemiBold,
                                        maxLines = 1, softWrap = false)
                                }
                                Text(sample.channelName, Modifier.weight(1f, fill = false).allowsTruncation("matched channel name beside its category pill"),
                                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (sample.categoryName.isNotBlank()) {
                                    LiveMetaPill(sample.categoryName, fill = Palette.raised, ink = Palette.secondary)
                                }
                            }
                            if (sample.streams.isNotEmpty()) {
                                val summary = sample.streams.joinToString(", ") { stream ->
                                    val parts = listOfNotNull(
                                        stream.streamName,
                                        stream.quality.takeIf { it.isNotBlank() },
                                        stream.method.takeIf { it.isNotBlank() }?.let { "[$it]" },
                                    )
                                    parts.joinToString(" ")
                                }
                                Text(summary, fontSize = 12.sp, color = Palette.secondary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StreamHealthCard(
    status: LiveHealthStatus?,
    refreshed: PartRead?,
    unread: UnreadPart?,
    busy: Boolean,
    hasLineup: Boolean,
    selectedScope: String,
    onSelectScope: (String) -> Unit,
    onStart: () -> Unit,
    onCancel: (() -> Unit)?,
    onRefresh: () -> Unit,
) {
    val running = status?.running == true
    val refreshing = refreshed == PartRead.ReadingAgain
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.surface) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Stream Health Check", Modifier.weight(1f, fill = false).allowsTruncation("stream health heading beside its status pill"),
                    fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (status != null) LiveMetaPill(
                    when {
                        status.running -> "Running on server · ${status.checked} / ${status.total}"
                        status.completed -> "Completed"
                        status.cancelled -> "Stopped"
                        else -> "Idle"
                    },
                    fill = if (status.running) Palette.accent.copy(alpha = 0.2f) else Palette.raised,
                    ink = if (status.running) Palette.accent else Palette.secondary,
                )
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Palette.background)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Lucide.Server, null, Modifier.size(15.dp), tint = Palette.accent)
                Text(
                    "Runs in the background on your VIPTV server — safe to leave this page and check back anytime.",
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = Palette.body,
                )
            }
            Text(
                "Probes channel streams to prioritize healthy sources and demote offline ones. Skipped or rate-limited streams are never marked dead.",
                fontSize = 13.sp,
                color = Palette.secondary,
            )
            unread?.let { UnreadPartLine(it) }
            if (hasLineup && status != null && !status.running) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OrganizePill("Active lineup", selectedScope == "lineup") { onSelectScope("lineup") }
                    OrganizePill("All channels (first 200)", selectedScope == "all") { onSelectScope("all") }
                }
            }
            if (status != null && status.running) {
                if (status.total > 0L) {
                    LinearProgressIndicator(
                        progress = { (status.checked.toFloat() / status.total.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                        color = Palette.accent,
                        trackColor = Palette.raised,
                    )
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.accent)
                }
                val scopeLabel = if (status.scope == "lineup") "active lineup" else "all channels"
                Text(
                    "Auto-updating every 2s · Checking $scopeLabel (${status.checked} of ${status.total})",
                    fontSize = 12.sp,
                    color = Palette.secondary,
                )
            }
            if (status != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("Alive", status.alive.toString(), Palette.segmentCredits, Modifier.weight(1f))
                StatTile("Dead", status.dead.toString(), Palette.danger, Modifier.weight(1f))
                StatTile("Skipped", status.skipped.toString(), Palette.secondary, Modifier.weight(1f))
            }
            FormFailure(HEALTH_NOT_REFRESHED.takeIf { refreshed == PartRead.Failed }, fontSize = 13.sp, lineHeight = 19.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onStart,
                    enabled = !busy && status != null && !running,
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Lucide.Gauge, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (running) "Running on server…" else "Check stream health")
                }
                if (running && onCancel != null) {
                    OutlinedButton(
                        onClick = onCancel,
                        enabled = !busy,
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Lucide.Square, null, Modifier.size(14.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Stop check")
                    }
                }
                if (status != null) OutlinedButton(
                    onClick = onRefresh,
                    enabled = !busy && !refreshing,
                    shape = RoundedCornerShape(12.dp),
                ) {
                    if (!refreshing) {
                        Icon(Lucide.RefreshCw, null, Modifier.size(15.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    FormSaveLabel(refreshing, HEALTH_REFRESH, HEALTH_REFRESHING)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EpgHealCard(
    result: LiveEpgHealResult?,
    busy: Boolean,
    pinChannelId: String,
    pinEpgId: String,
    onPinChannelIdChange: (String) -> Unit,
    onPinEpgIdChange: (String) -> Unit,
    onPreview: () -> Unit,
    onHeal: () -> Unit,
    onPin: () -> Unit,
    onClearPin: () -> Unit,
) {
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.surface) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("EPG Auto-Match & Heal", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Palette.text)
            Text(
                "Scans channels without program guides and attaches verified EPG IDs automatically.",
                fontSize = 13.sp,
                color = Palette.secondary,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onPreview, enabled = !busy, shape = RoundedCornerShape(12.dp)) {
                    Icon(Lucide.Search, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Preview EPG heal")
                }
                Button(
                    onClick = onHeal,
                    enabled = !busy,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.accent, contentColor = Palette.background),
                ) {
                    Icon(Lucide.Sparkles, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Heal missing guides", fontWeight = FontWeight.SemiBold)
                }
            }
            result?.let { heal ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatTile("Scanned", heal.scanned.toString(), Palette.body, Modifier.weight(1f))
                    StatTile("Missing", heal.missingBefore.toString(), Palette.secondary, Modifier.weight(1f))
                    StatTile("Healed", heal.healed.toString(), Palette.segmentCredits, Modifier.weight(1f))
                    StatTile("Remaining", heal.remainingMissing.toString(), Palette.tertiary, Modifier.weight(1f))
                }
                if (heal.samples.isNotEmpty()) {
                    Text(
                        if (heal.applied) "Healed guide samples" else "Preview guide matches",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Palette.secondary,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        heal.samples.take(10).forEach { sample ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Palette.background)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(sample.channelName, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(sample.epgId, fontSize = 12.sp, color = Palette.secondary, modifier = Modifier.widthIn(max = 120.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (sample.method.isNotBlank()) {
                                    LiveMetaPill(sample.method, fill = Palette.raised, ink = Palette.tertiary)
                                }
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = Palette.raised)
            Text("Manual EPG Pin", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Palette.text)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                AppTextField(
                    value = pinChannelId,
                    onValueChange = onPinChannelIdChange,
                    modifier = Modifier.widthIn(min = 180.dp, max = 260.dp),
                    label = "Channel ID",
                    enabled = !busy,
                )
                AppTextField(
                    value = pinEpgId,
                    onValueChange = onPinEpgIdChange,
                    modifier = Modifier.widthIn(min = 180.dp, max = 260.dp),
                    label = "EPG ID",
                    placeholder = "e.g. ESPN.us",
                    enabled = !busy,
                )
                OutlinedButton(
                    onClick = onPin,
                    enabled = !busy && pinChannelId.isNotBlank() && pinEpgId.isNotBlank(),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Lucide.Pin, null, Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Pin guide")
                }
                TextButton(
                    onClick = onClearPin,
                    enabled = !busy && pinChannelId.isNotBlank(),
                ) {
                    Text("Clear pin")
                }
            }
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, ink: Color, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.background)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = ink)
        Text(label, fontSize = 11.sp, color = Palette.secondary)
    }
}
