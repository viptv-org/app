package org.viptv.app.features.live

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.*
import org.viptv.app.components.Button
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.app.theme.Palette

private const val Conflict = "Sources with conflicting labels are hidden."
private const val NoMatch = "No clear match."

private class ReviewRow(val gap: LineupGap, val choice: GapChoice?, val index: Int) {
    val key = "${gap.number}.$index"
}

private class ReviewList(snapshot: LineupGaps?, showAll: Boolean) {
    private val gaps = snapshot?.gaps.orEmpty()
    val matched = gaps.count { it.choices.isNotEmpty() }
    val filter = matched > 0 && matched < gaps.size
    val summary = "US Combined · ${gaps.size} missing · $matched with suggestions"
    val rows = buildList {
        for (gap in gaps) {
            if (gap.choices.isEmpty()) {
                if (showAll || matched == 0) add(ReviewRow(gap, null, 0))
            } else gap.choices.forEachIndexed { index, choice -> add(ReviewRow(gap, choice, index)) }
        }
    }
}

@Composable
internal fun ReviewContent(
    review: LineupReview,
    metrics: ReviewMetrics,
    compact: Boolean,
    handle: Modifier,
    touch: Boolean,
    send: (ReviewAction) -> Unit,
) {
    val list = remember(review.snapshot, review.showAll) { ReviewList(review.snapshot, review.showAll) }
    val state = rememberPageListState()
    val scope = rememberCoroutineScope()
    val nav = remember(state) { ReviewNavigation(scope, state) }
    val order = remember(review.problem, review.request, review.addition, review.choices.isEmpty(), list, compact) {
        ReviewOrder(review, list.rows.size, list.filter, compact)
    }
    LaunchedEffect(order) { nav.restore(order) }
    val title = @Composable {
        ReviewTitleRow(metrics, handle, touch, nav.control(ReviewStop.Close, ReviewAction.Close)) { send(ReviewAction.Close) }
    }
    val footer = @Composable { if (list.matched > 0) ReviewFooter(review, metrics, nav, send) }
    Column(Modifier.fillMaxWidth().onPreviewKeyEvent { nav.key(it, order, send) }) {
        if (!compact) title()
        val fill = !metrics.phone || list.matched > 0 || review.request != null
        FocusLazyColumn(Modifier.fillMaxWidth().weight(1f, fill = fill), state, tvScale = metrics.scale, topEdgeFade = false,
            contentPadding = PaddingValues(vertical = metrics.gap / 2)) {
            item(key = "summary") {
                Column(verticalArrangement = Arrangement.spacedBy(metrics.gap / 2)) {
                    if (compact) title()
                    ReviewSummary(review, list, metrics, nav, send)
                }
            }
            itemsIndexed(list.rows, key = { _, row -> row.key }) { index, row ->
                ReviewStation(row, metrics, review, nav, index, send)
            }
            if (compact && list.matched > 0) item(key = "add") { footer() }
        }
        if (!compact) footer()
    }
}

@Composable
private fun ReviewSummary(review: LineupReview, list: ReviewList, m: ReviewMetrics, nav: ReviewNavigation, send: (ReviewAction) -> Unit) {
    val snapshot = review.snapshot
    Text(if (snapshot == null) "US Combined" else list.summary, Modifier.announce(),
        fontSize = m.row, lineHeight = m.line, fontWeight = FontWeight.SemiBold, color = Palette.body)
    if (list.matched > 0) {
        Text("Choose one source per channel. Select it again to clear it. Existing channels stay as they are.",
            fontSize = m.meta, lineHeight = m.line, color = Palette.secondary)
        Text("A listing doesn’t confirm playback or audio language.", fontSize = m.meta, lineHeight = m.line, color = Palette.secondary)
    }
    review.result?.let {
        Text(it, Modifier.announce(), fontSize = m.row, color = Palette.accent, fontWeight = FontWeight.SemiBold)
    }
    if (review.addition != null && review.choices.isEmpty()) {
        val undoing = review.saving == ReviewWrite.Undo
        ReviewButton(if (undoing) "Undoing…" else "Undo last addition", m, review.canUndo, nav.control(ReviewStop.Undo, ReviewAction.Undo.takeIf { review.canUndo }), pending = undoing) {
            send(ReviewAction.Undo)
        }
    }
    review.problem?.takeUnless { it == ReviewProblem.Add }?.let { problem ->
        Text(problem.message, Modifier.announce(), fontSize = m.row, lineHeight = m.line, color = Palette.danger)
        if (problem.refresh || problem == ReviewProblem.Read) ReviewButton(if (problem.refresh) "Refresh" else "Try again", m, true,
            nav.control(ReviewStop.Retry, ReviewAction.Refresh)) {
            send(ReviewAction.Refresh)
        }
    }
    when {
        snapshot == null && review.request != null -> ListRowSkeleton(rows = 4, scale = m.scale, card = SkeletonCard(
            height = m.buttonHeight, radius = m.radius, color = Palette.raised, padding = PaddingValues(12.dp * m.scale)))
        snapshot == null -> Unit
        list.matched == 0 -> Text(if (snapshot.gaps.isEmpty()) "No channels are missing." else "No suggestions available.",
            Modifier.announce(), color = Palette.text, fontSize = m.row, fontWeight = FontWeight.SemiBold)
        list.filter -> ReviewFilter(m, review.showAll, review.request == null, nav) { send(ReviewAction.ShowAll) }
    }
}

@Composable
private fun ReviewFilter(m: ReviewMetrics, checked: Boolean, enabled: Boolean, nav: ReviewNavigation, toggle: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val light = if (m.tv) focused else checked
    val ink = if (light) Palette.background else Palette.text
    val shape = RoundedCornerShape(50)
    Row(nav.control(ReviewStop.Filter, ReviewAction.ShowAll.takeIf { enabled })
        .heightIn(min = if (m.tv) 68.dp * m.scale else 48.dp)
        .onFocusLook { focused = it }.insetFocusOutline(focused && !m.tv, 24.dp, darkGap = 1.dp).clip(shape)
        .background(if (light) Palette.text else Palette.raised)
        .pointerToggleable(checked, enabled, Role.Checkbox, shape) { toggle() }
        .padding(horizontal = if (m.tv) 24.dp * m.scale else 16.dp, vertical = 8.dp * m.scale),
        horizontalArrangement = Arrangement.spacedBy(8.dp * m.scale), verticalAlignment = Alignment.CenterVertically) {
        if (checked) Icon(Lucide.Check, null, Modifier.size(if (m.tv) 24.dp * m.scale else 16.dp), ink)
        Text("Show all missing", color = ink, fontSize = m.meta, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ReviewStation(row: ReviewRow, m: ReviewMetrics, review: LineupReview, nav: ReviewNavigation, index: Int, send: (ReviewAction) -> Unit) {
    val gap = row.gap
    val title = "${gap.number} · ${gap.name}"
    val choice = row.choice
    val first = row.index == 0
    val checked = choice != null && review.choices[gap.number] == choice.id
    val enabled = review.request == null && (review.choices.size < MaxGapChoices || gap.number in review.choices)
    val shape = RoundedCornerShape(m.radius)
    var focused by remember { mutableStateOf(false) }
    val light = m.tv && focused
    val text = when {
        light -> Palette.background
        choice != null && !enabled -> Palette.tertiary
        else -> Palette.text
    }
    val secondary = if (light) Palette.background.copy(alpha = .78f) else Palette.secondary
    val action = choice?.takeIf { enabled }?.let { ReviewAction.Choose(gap.number, it.id) }
    val frame = nav.control(ReviewStop.Source(index), action).fillMaxWidth().heightIn(min = if (m.tv) 80.dp * m.scale else 48.dp)
        .onFocusLook { focused = it }.insetFocusOutline(focused && !m.tv, m.radius, darkGap = 1.dp)
        .clip(shape).background(if (light) Palette.text else Palette.raised)
        .then(if (checked && !light) Modifier.border(1.dp, Palette.accent, shape) else Modifier)
    val padding = PaddingValues(horizontal = if (m.tv) 20.dp * m.scale else 14.dp, vertical = if (m.tv) 16.dp * m.scale else 12.dp)
    Column(Modifier.fillMaxWidth().padding(top = if (first) m.gap else m.gap / 2).scrollsAsOne()) {
        if (choice == null) {
            Column(frame.getsFocusBack().focusable().padding(padding).semantics(mergeDescendants = true) {}) {
                StationHeading(title, gap, m, text, secondary)
                Text(if (gap.conflict) Conflict else NoMatch, fontSize = m.meta, lineHeight = m.line, color = secondary)
            }
        } else {
            if (first) {
                StationHeading(title, gap, m, Palette.text, Palette.secondary)
                if (gap.conflict) Text(Conflict, fontSize = m.meta, lineHeight = m.line, color = Palette.secondary)
                Spacer(Modifier.height(m.gap / 2))
            }
            val evidence = when (choice.evidence) {
                MatchEvidence.Name -> "Exact name"
                MatchEvidence.Alias -> "Alternate name"
                MatchEvidence.Platform -> "Platform label"
            }
            val detail = "$evidence · " + if (choice.listingNow) "Listing now" else "No current listing"
            val spoken = "$title, ${gap.category}, ${choice.stream}, ${choice.source}, $detail"
            Row(frame.semantics { contentDescription = spoken }
                .then(if (enabled) Modifier else Modifier.getsFocusBack().focusable())
                .pointerToggleable(checked, enabled, Role.Checkbox, shape) { action?.let(send) }
                .padding(padding), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp * m.scale)) {
                Column(Modifier.weight(1f).clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(3.dp * m.scale)) {
                    Text(choice.stream, color = text, fontSize = m.row, lineHeight = m.line, fontWeight = FontWeight.SemiBold)
                    Text(choice.source, color = secondary, fontSize = m.meta, lineHeight = m.line)
                    Text(detail, color = secondary, fontSize = m.meta, lineHeight = m.line)
                }
                val check = Modifier.size(if (m.tv) 28.dp * m.scale else 20.dp)
                if (checked) Icon(Lucide.Check, null, check, tint = if (light) Palette.background else Palette.accent)
                else Spacer(check)
            }
        }
    }
}

@Composable
private fun StationHeading(title: String, gap: LineupGap, m: ReviewMetrics, ink: Color, secondary: Color) {
    Text(title, Modifier.semantics { heading() }, fontSize = m.heading, lineHeight = m.line, color = ink, fontWeight = FontWeight.Bold)
    Text(gap.category, fontSize = m.meta, lineHeight = m.line, color = secondary)
}

@Composable
private fun ReviewFooter(review: LineupReview, m: ReviewMetrics, nav: ReviewNavigation, send: (ReviewAction) -> Unit) {
    val count = review.choices.size
    val adding = review.saving == ReviewWrite.Add
    val label = when {
        adding -> "Adding…"
        count == 0 -> "Add channels"
        else -> "Add ${channelCount(count)}"
    }
    Column(Modifier.fillMaxWidth().padding(top = m.gap / 2, bottom = if (m.phone) 12.dp else 0.dp),
        verticalArrangement = Arrangement.spacedBy(m.gap / 2)) {
        if (review.problem == ReviewProblem.Add) Text(review.problem.message, Modifier.announce(), color = Palette.danger,
            fontSize = m.row, lineHeight = m.line)
        if (count == MaxGapChoices) Text("You can add up to 50 channels at a time.", Modifier.announce(), color = Palette.secondary,
            fontSize = m.meta, lineHeight = m.line)
        val enabled = count > 0 && review.request == null
        ReviewButton(label, m, enabled, nav.control(ReviewStop.Add, ReviewAction.Add.takeIf { enabled }), pending = adding) { send(ReviewAction.Add) }
    }
}

@Composable
private fun ReviewButton(label: String, m: ReviewMetrics, enabled: Boolean, target: Modifier, pending: Boolean = false, activate: () -> Unit) {
    val modifier = target.fillMaxWidth().heightIn(min = m.buttonHeight).announce().blockPendingPress(enabled)
        .then(if (pending) Modifier.semantics { disabled() } else Modifier)
    if (m.tv) TvAction(modifier, m.scale, primary = true, enabled = enabled, keepFocus = pending, activate = activate) { ink ->
        Text(label, color = ink, fontSize = m.row, fontWeight = FontWeight.SemiBold)
    } else Button({ if (enabled) activate() }, modifier, enabled || pending) {
        Text(label, fontWeight = FontWeight.SemiBold)
    }
}

private fun Modifier.announce() = semantics { liveRegion = LiveRegionMode.Polite }
