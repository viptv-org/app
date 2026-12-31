package org.viptv.app.features.live

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import org.viptv.app.components.FocusLazyRow as LazyRow
import org.viptv.app.components.FormFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.TvAction
import org.viptv.app.components.closesOnBack
import org.viptv.app.components.readsInFull
import org.viptv.app.components.TvTextField
import org.viptv.app.components.TvUnreadPart
import org.viptv.app.components.claim
import org.viptv.app.components.frameDelay
import org.viptv.app.connection.*
import org.viptv.app.state.LiveOrganizeState
import org.viptv.app.state.PartRead
import org.viptv.app.theme.Palette

private enum class TvOrganizeSection(val label: String) {
    ModeAndLineup("Mode & Lineup"),
    Categories("Categories"),
    Tools("Health & EPG"),
}

@Composable
internal fun TvLiveOrganizeScreen(
    state: LiveOrganizeState,
    onClose: () -> Unit,
    onRefresh: () -> Unit,
    onUpdateSettings: (LiveViewSettings) -> Unit,
    onToggleCategory: (sourceId: String, categoryId: String, hidden: Boolean) -> Unit,
    onBulkSetHidden: (List<LiveCategoryRuleItem>, Boolean) -> Unit,
    onPreviewLineup: (lineupId: String, sensitivity: String, preserveExisting: Boolean) -> Unit,
    onApplyLineup: (lineupId: String, sensitivity: String, preserveExisting: Boolean) -> Unit,
    onStartHealthCheck: () -> Unit,
    onRefreshHealthCheck: () -> Unit,
    onPollHealthCheck: () -> Unit,
    onRunEpgHeal: (Boolean) -> Unit,
    onCancelHealthCheck: (() -> Unit)? = null,
    reviewControls: ReviewControls? = null,
) {
    var section by remember { mutableStateOf(TvOrganizeSection.ModeAndLineup) }
    var search by remember { mutableStateOf("") }
    var visibility by remember { mutableStateOf("all") }
    var selectedPresetId by remember(state.settings.activeLineupId, state.presets) {
        mutableStateOf(state.settings.activeLineupId ?: state.presets.firstOrNull()?.id.orEmpty())
    }
    var sensitivity by remember { mutableStateOf("balanced") }
    var preserveExisting by remember { mutableStateOf(false) }

    val initialTab = reviewControls?.section ?: remember { FocusRequester() }
    LaunchedEffect(Unit) {
        repeat(15) {
            withFrameNanos { }
            if (runCatching { initialTab.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    val checking = state.healthStatus?.running == true
    LaunchedEffect(checking) {
        while (checking) {
            frameDelay(2_000)
            onPollHealthCheck()
        }
    }

    val filteredCategories = remember(state.categories, search, visibility) {
        filterLiveCategories(state.categories, search, visibility, null)
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Palette.background)
            .closesOnBack(close = onClose),
    ) {
        val scale = maxWidth / 1920.dp
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 96.dp * scale, vertical = 32.dp * scale),
            verticalArrangement = Arrangement.spacedBy(18.dp * scale),
        ) {
            // Header
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp * scale),
            ) {
                TvAction(
                    Modifier.heightIn(min = 56.dp * scale),
                    scale,
                    cornerRadius = 28.dp * scale,
                    background = Palette.surface,
                    contentPadding = PaddingValues(horizontal = 24.dp * scale),
                    activate = onClose,
                ) { ink ->
                    Icon(Lucide.ArrowLeft, null, Modifier.size(22.dp * scale), tint = ink)
                    Spacer(Modifier.width(10.dp * scale))
                    Text("Back", color = ink, fontSize = (22 * scale).sp, fontWeight = FontWeight.SemiBold)
                }
                Column(Modifier.weight(1f)) {
                    Text("Live TV Organizer", fontSize = (38 * scale).sp, fontWeight = FontWeight.Bold, color = Palette.text)
                    val modeText = when (state.settings.mode) {
                        "lineup" -> "Mode: Rebuilt lineup" + (liveLineupDisplayName(state.settings.activeLineupId, state.presets)?.let { " · $it" } ?: "")
                        "combined" -> "Mode: Combined sources"
                        else -> "Mode: Raw categories"
                    }
                    Text(modeText, fontSize = (20 * scale).sp, color = Palette.secondary)
                }
                TvAction(
                    Modifier.heightIn(min = 56.dp * scale),
                    scale,
                    cornerRadius = 28.dp * scale,
                    enabled = !state.busy,
                    background = Palette.surface,
                    contentPadding = PaddingValues(horizontal = 24.dp * scale),
                    activate = onRefresh,
                ) { ink ->
                    Icon(Lucide.RefreshCw, null, Modifier.size(20.dp * scale), tint = ink)
                    Spacer(Modifier.width(10.dp * scale))
                    Text("Refresh", color = ink, fontSize = (20 * scale).sp, fontWeight = FontWeight.SemiBold)
                }
            }

            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.accent)

            state.error?.let { message ->
                Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Palette.danger, fontSize = (21 * scale).sp, lineHeight = (28 * scale).sp)
            }
            state.notice?.let { message ->
                Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Palette.accent, fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp)
            }

            // Section Tabs
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(14.dp * scale),
                tvScale = scale,
            ) {
                TvOrganizeSection.entries.forEachIndexed { index, item ->
                    item(key = item.name) {
                        val selected = section == item
                        TvAction(
                            Modifier.heightIn(min = 58.dp * scale),
                            scale,
                            requester = if (index == 0) initialTab else null,
                            selected = selected,
                            cornerRadius = 29.dp * scale,
                            background = if (selected) Palette.body else Palette.surface,
                            contentPadding = PaddingValues(horizontal = 28.dp * scale),
                            activate = { section = item },
                        ) { ink ->
                            Text(
                                item.label,
                                color = if (selected && ink == Palette.text) Palette.background else ink,
                                fontSize = (22 * scale).sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            // Tab Body
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                tvScale = scale,
                contentPadding = PaddingValues(bottom = 48.dp * scale),
                verticalArrangement = Arrangement.spacedBy(14.dp * scale),
            ) {
                when (section) {
                    TvOrganizeSection.ModeAndLineup -> {
                        item(key = "tv-mode-heading") {
                            Text("Display Mode", fontSize = (24 * scale).sp, fontWeight = FontWeight.Bold, color = Palette.text)
                        }
                        item(key = "tv-mode-row") {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                                listOf(
                                    Triple("raw", "Raw categories", "Provider categories with hide/show"),
                                    Triple("combined", "Combined", "All enabled playlists merged"),
                                    Triple("lineup", "Rebuilt lineup", "Curated guide with failover"),
                                ).forEach { (id, label, detail) ->
                                    val selected = state.settings.mode == id
                                    var focused by remember { mutableStateOf(false) }
                                    TvAction(
                                        Modifier.weight(1f).heightIn(min = 104.dp * scale),
                                        scale,
                                        enabled = !state.busy,
                                        selected = selected,
                                        background = if (selected) Palette.raised else Palette.surface,
                                        cornerRadius = 16.dp * scale,
                                        arrangement = Arrangement.Start,
                                        contentPadding = PaddingValues(horizontal = 24.dp * scale, vertical = 16.dp * scale),
                                        onFocusedChanged = { focused = it },
                                        activate = { onUpdateSettings(state.settings.copy(mode = id)) },
                                    ) { ink ->
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
                                            Text(label, color = ink, fontSize = (24 * scale).sp, fontWeight = FontWeight.Bold)
                                            Text(detail, Modifier.readsInFull(focused), color = ink.copy(alpha = 0.72f), fontSize = (18 * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                        item(key = "tv-toggles") {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                                TvToggleRow(
                                    label = "Combine all sources in Raw mode",
                                    enabledState = state.settings.combineSources,
                                    busy = state.busy,
                                    scale = scale,
                                    modifier = Modifier.weight(1f),
                                ) { onUpdateSettings(state.settings.copy(combineSources = !state.settings.combineSources)) }
                                TvToggleRow(
                                    label = "Auto-heal missing EPG",
                                    enabledState = state.settings.autoEpgHeal,
                                    busy = state.busy,
                                    scale = scale,
                                    modifier = Modifier.weight(1f),
                                ) { onUpdateSettings(state.settings.copy(autoEpgHeal = !state.settings.autoEpgHeal)) }
                            }
                        }
                        if (reviewControls != null && state.review != null && state.review.problem?.refused != true) {
                            item(key = "review-gaps") {
                                ReviewEntry(reviewControls, state, scale)
                            }
                        }
                        item(key = "tv-sensitivity") {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp * scale)) {
                                Text("Lineup Presets & Sensitivity", fontSize = (24 * scale).sp, fontWeight = FontWeight.Bold, color = Palette.text)
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp * scale)) {
                                    LiveLineupSensitivities.forEach { option ->
                                        val selected = sensitivity == option.id
                                        TvAction(
                                            Modifier.heightIn(min = 52.dp * scale),
                                            scale,
                                            selected = selected,
                                            cornerRadius = 26.dp * scale,
                                            background = if (selected) Palette.body else Palette.surface,
                                            contentPadding = PaddingValues(horizontal = 22.dp * scale),
                                            activate = { sensitivity = option.id },
                                        ) { ink ->
                                            Text(
                                                option.label,
                                                color = if (selected && ink == Palette.text) Palette.background else ink,
                                                fontSize = (20 * scale).sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                    TvAction(
                                        Modifier.heightIn(min = 52.dp * scale),
                                        scale,
                                        selected = preserveExisting,
                                        cornerRadius = 26.dp * scale,
                                        background = if (preserveExisting) Palette.raised else Palette.surface,
                                        contentPadding = PaddingValues(horizontal = 22.dp * scale),
                                        activate = { preserveExisting = !preserveExisting },
                                    ) { ink ->
                                        Text(
                                            if (preserveExisting) "Preserve existing: On" else "Preserve existing: Off",
                                            color = ink,
                                            fontSize = (20 * scale).sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                        items(state.presets, key = { "tv-preset:${it.id}" }) { preset ->
                            val selected = preset.id == selectedPresetId
                            var focused by remember { mutableStateOf(false) }
                            TvAction(
                                Modifier.fillMaxWidth().heightIn(min = 86.dp * scale),
                                scale,
                                selected = selected,
                                background = if (selected) Palette.raised else Palette.surface,
                                cornerRadius = 14.dp * scale,
                                arrangement = Arrangement.Start,
                                contentPadding = PaddingValues(horizontal = 24.dp * scale, vertical = 14.dp * scale),
                                onFocusedChanged = { focused = it },
                                activate = { selectedPresetId = preset.id },
                            ) { ink ->
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
                                    Text(
                                        listOfNotNull(preset.country.takeIf { it.isNotBlank() }, preset.name).joinToString(" · "),
                                        color = ink,
                                        fontSize = (24 * scale).sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    val summary = preset.description.ifBlank { null }
                                    Text(
                                        listOfNotNull("${preset.channelCount} ch · ${preset.categoryCount} categories", summary).joinToString(" — "),
                                        Modifier.readsInFull(focused),
                                        color = ink.copy(alpha = 0.7f),
                                        fontSize = (18 * scale).sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (selected) {
                                    Text("Selected", color = ink, fontSize = (20 * scale).sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        item(key = "tv-lineup-actions") {
                            Row(horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                                TvAction(
                                    Modifier.heightIn(min = 68.dp * scale),
                                    scale,
                                    enabled = !state.busy && selectedPresetId.isNotBlank(),
                                    background = Palette.surface,
                                    cornerRadius = 14.dp * scale,
                                    contentPadding = PaddingValues(horizontal = 28.dp * scale),
                                    activate = { onPreviewLineup(selectedPresetId, sensitivity, preserveExisting) },
                                ) { ink ->
                                    Text("Preview matches", color = ink, fontSize = (22 * scale).sp, fontWeight = FontWeight.Bold)
                                }
                                TvAction(
                                    Modifier.heightIn(min = 68.dp * scale),
                                    scale,
                                    primary = true,
                                    enabled = !state.busy && selectedPresetId.isNotBlank(),
                                    cornerRadius = 14.dp * scale,
                                    contentPadding = PaddingValues(horizontal = 32.dp * scale),
                                    activate = { onApplyLineup(selectedPresetId, sensitivity, preserveExisting) },
                                ) { ink ->
                                    Text("Apply & Rebuild Lineup", color = ink, fontSize = (22 * scale).sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        state.preview?.let { preview ->
                            item(key = "tv-lineup-preview") {
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp * scale))
                                        .background(Palette.surface)
                                        .padding(24.dp * scale),
                                    verticalArrangement = Arrangement.spacedBy(8.dp * scale),
                                ) {
                                    Text(
                                        "${preview.matchedChannels} / ${preview.totalLineupChannels} channels · ${preview.matchedStreams} streams matched",
                                        fontSize = (24 * scale).sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Palette.text,
                                    )
                                    preview.samples.take(5).forEach { sample ->
                                        val streams = sample.streams.joinToString(", ") { "${it.streamName} [${it.method}]" }
                                        Text(
                                            "${sample.channelName} → $streams",
                                            Modifier.readsInFull(true),
                                            fontSize = (18 * scale).sp,
                                            color = Palette.secondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    TvOrganizeSection.Categories -> {
                        item(key = "tv-cat-controls") {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp * scale),
                                ) {
                                    TvTextField(
                                        value = search,
                                        onValueChange = { search = it.take(80) },
                                        scale = scale,
                                        modifier = Modifier.width(520.dp * scale),
                                        placeholder = "Search categories",
                                        imeAction = ImeAction.Done,
                                    )
                                    listOf("all" to "All", "visible" to "Visible", "hidden" to "Hidden").forEach { (id, label) ->
                                        val selected = visibility == id
                                        TvAction(
                                            Modifier.heightIn(min = 56.dp * scale),
                                            scale,
                                            selected = selected,
                                            cornerRadius = 28.dp * scale,
                                            background = if (selected) Palette.body else Palette.surface,
                                            contentPadding = PaddingValues(horizontal = 22.dp * scale),
                                            activate = { visibility = id },
                                        ) { ink ->
                                            Text(
                                                label,
                                                color = if (selected && ink == Palette.text) Palette.background else ink,
                                                fontSize = (20 * scale).sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                    val hideable = filteredCategories.filterNot { it.hidden }
                                    val showable = filteredCategories.filter { it.hidden }
                                    TvAction(
                                        Modifier.heightIn(min = 56.dp * scale),
                                        scale,
                                        enabled = !state.busy && hideable.isNotEmpty(),
                                        background = Palette.surface,
                                        cornerRadius = 28.dp * scale,
                                        contentPadding = PaddingValues(horizontal = 20.dp * scale),
                                        activate = { onBulkSetHidden(hideable, true) },
                                    ) { ink ->
                                        Text("Hide matching", color = ink, fontSize = (20 * scale).sp, fontWeight = FontWeight.SemiBold)
                                    }
                                    TvAction(
                                        Modifier.heightIn(min = 56.dp * scale),
                                        scale,
                                        enabled = !state.busy && showable.isNotEmpty(),
                                        background = Palette.surface,
                                        cornerRadius = 28.dp * scale,
                                        contentPadding = PaddingValues(horizontal = 20.dp * scale),
                                        activate = { onBulkSetHidden(showable, false) },
                                    ) { ink ->
                                        Text("Show matching", color = ink, fontSize = (20 * scale).sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                        if (filteredCategories.isEmpty()) {
                            item(key = "tv-cat-empty") {
                                Text("No categories match.", color = Palette.secondary, fontSize = (22 * scale).sp)
                            }
                        } else {
                            items(filteredCategories, key = { "tv-cat:${it.key}" }) { item ->
                                var focused by remember { mutableStateOf(false) }
                                TvAction(
                                    Modifier.fillMaxWidth().heightIn(min = 82.dp * scale),
                                    scale,
                                    enabled = !state.busy,
                                    background = Palette.surface,
                                    cornerRadius = 14.dp * scale,
                                    arrangement = Arrangement.Start,
                                    contentPadding = PaddingValues(horizontal = 24.dp * scale),
                                    onFocusedChanged = { focused = it },
                                    activate = { onToggleCategory(item.sourceId, item.categoryId, !item.hidden) },
                                ) { ink ->
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp * scale)) {
                                        Text(
                                            item.displayName,
                                            Modifier.readsInFull(focused),
                                            color = if (item.hidden && ink == Palette.text) Palette.tertiary else ink,
                                            fontSize = (24 * scale).sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            listOfNotNull(
                                                item.sourceName,
                                                "${item.channelCount} ch",
                                                "18+".takeIf { item.isAdult },
                                            ).joinToString(" · "),
                                            Modifier.readsInFull(focused),
                                            color = ink.copy(alpha = 0.7f),
                                            fontSize = (18 * scale).sp,
                                            maxLines = 1,
                                        )
                                    }
                                    Text(
                                        if (item.hidden) "Hidden" else "Visible",
                                        color = if (item.hidden) ink.copy(alpha = 0.6f) else ink,
                                        fontSize = (22 * scale).sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }

                    TvOrganizeSection.Tools -> {
                        item(key = "tv-health") {
                            val health = state.healthStatus
                            val healthAction = remember { FocusRequester() }
                            val refreshing = state.refreshedHealth == PartRead.ReadingAgain
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp * scale))
                                    .background(Palette.surface)
                                    .padding(24.dp * scale),
                                verticalArrangement = Arrangement.spacedBy(14.dp * scale),
                            ) {
                                Text("Stream Health Check", fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold, color = Palette.text)
                                Text(
                                    "Runs in the background on your VIPTV server — safe to leave this screen.",
                                    fontSize = (19 * scale).sp,
                                    color = Palette.body,
                                )
                                TvUnreadPart(state.unreadHealthPart(onRefreshHealthCheck), scale) { healthAction.claim() }
                                if (health != null) Text(
                                    if (health.running) "Running on server: ${health.checked} / ${health.total} (auto-updating)… Skipped streams are never marked dead."
                                    else "Alive: ${health.alive} · Dead: ${health.dead} · Skipped: ${health.skipped} (skipped streams are never marked dead)",
                                    fontSize = (20 * scale).sp,
                                    color = Palette.secondary,
                                )
                                FormFailure(HEALTH_NOT_REFRESHED.takeIf { state.refreshedHealth == PartRead.Failed },
                                    fontSize = (20 * scale).sp, lineHeight = (28 * scale).sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                                    TvAction(
                                        Modifier.heightIn(min = 66.dp * scale),
                                        scale,
                                        primary = true,
                                        requester = healthAction.takeUnless { checking },
                                        enabled = !state.busy && health != null && !checking,
                                        cornerRadius = 14.dp * scale,
                                        contentPadding = PaddingValues(horizontal = 28.dp * scale),
                                        activate = onStartHealthCheck,
                                    ) { ink ->
                                        Text(if (checking) "Running on server…" else "Check stream health", color = ink, fontSize = (22 * scale).sp, fontWeight = FontWeight.Bold)
                                    }
                                    if (checking && onCancelHealthCheck != null) {
                                        TvAction(
                                            Modifier.heightIn(min = 66.dp * scale),
                                            scale,
                                            requester = healthAction,
                                            enabled = !state.busy,
                                            background = Palette.raised,
                                            cornerRadius = 14.dp * scale,
                                            contentPadding = PaddingValues(horizontal = 24.dp * scale),
                                            activate = onCancelHealthCheck,
                                        ) { ink ->
                                            Text("Stop check", color = ink, fontSize = (22 * scale).sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                    if (health != null) TvAction(
                                        Modifier.heightIn(min = 66.dp * scale),
                                        scale,
                                        enabled = !state.busy && !refreshing,
                                        keepFocus = true,
                                        background = Palette.raised,
                                        cornerRadius = 14.dp * scale,
                                        contentPadding = PaddingValues(horizontal = 24.dp * scale),
                                        activate = onRefreshHealthCheck,
                                    ) { ink ->
                                        if (refreshing) {
                                            MutationSpinner(24.dp, color = ink, strokeWidth = 3.dp, scale = scale)
                                            Spacer(Modifier.width(12.dp * scale))
                                        }
                                        Text(if (refreshing) HEALTH_REFRESHING else HEALTH_REFRESH, color = ink, fontSize = (22 * scale).sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                        item(key = "tv-epg") {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp * scale))
                                    .background(Palette.surface)
                                    .padding(24.dp * scale),
                                verticalArrangement = Arrangement.spacedBy(14.dp * scale),
                            ) {
                                Text("EPG Auto-Match & Heal", fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold, color = Palette.text)
                                state.epgHealResult?.let { heal ->
                                    Text(
                                        "Scanned: ${heal.scanned} · Missing: ${heal.missingBefore} · Healed: ${heal.healed} · Remaining: ${heal.remainingMissing}",
                                        fontSize = (20 * scale).sp,
                                        color = Palette.body,
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                                    TvAction(
                                        Modifier.heightIn(min = 66.dp * scale),
                                        scale,
                                        enabled = !state.busy,
                                        background = Palette.raised,
                                        cornerRadius = 14.dp * scale,
                                        contentPadding = PaddingValues(horizontal = 24.dp * scale),
                                        activate = { onRunEpgHeal(false) },
                                    ) { ink ->
                                        Text("Preview EPG heal", color = ink, fontSize = (22 * scale).sp, fontWeight = FontWeight.SemiBold)
                                    }
                                    TvAction(
                                        Modifier.heightIn(min = 66.dp * scale),
                                        scale,
                                        primary = true,
                                        enabled = !state.busy,
                                        cornerRadius = 14.dp * scale,
                                        contentPadding = PaddingValues(horizontal = 28.dp * scale),
                                        activate = { onRunEpgHeal(true) },
                                    ) { ink ->
                                        Text("Heal missing guides", color = ink, fontSize = (22 * scale).sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvToggleRow(
    label: String,
    enabledState: Boolean,
    busy: Boolean,
    scale: Float,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    TvAction(
        modifier.heightIn(min = 72.dp * scale),
        scale,
        enabled = !busy,
        background = Palette.surface,
        cornerRadius = 14.dp * scale,
        arrangement = Arrangement.Start,
        contentPadding = PaddingValues(horizontal = 24.dp * scale),
        onFocusedChanged = { focused = it },
        activate = onToggle,
    ) { ink ->
        Text(label, Modifier.weight(1f).readsInFull(focused), color = ink, fontSize = (20 * scale).sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(if (enabledState) "On" else "Off", color = ink.copy(alpha = 0.75f), fontSize = (20 * scale).sp, fontWeight = FontWeight.Bold)
    }
}
