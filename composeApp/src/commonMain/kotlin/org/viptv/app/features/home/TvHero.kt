package org.viptv.app.features.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.composables.icons.lucide.*
import org.viptv.app.components.TvMediaMetadata
import org.viptv.app.components.PageRestoreState
import org.viptv.app.components.TvAction
import org.viptv.app.components.pageAnchor
import org.viptv.app.components.tvHold
import org.viptv.app.components.PendingActionSpinner
import org.viptv.app.components.isPlayPending
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.TvRetryLabel
import org.viptv.app.components.TvRetryPadding
import org.viptv.app.components.saveActionName
import org.viptv.app.state.saveTarget
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

@Composable
internal fun TvHero(card: Card, open: (Card) -> Unit, play: (Card) -> Unit, first: FocusRequester? = null,
    down: FocusRequester? = null, indicators: Int = 1, selected: Int = 0, progress: HeroProgress? = null, focusEpoch: Int = 0, requestFocus: Boolean = false,
    save: (Card) -> Unit = {}, saved: Boolean = false, isSaved: (Card) -> Boolean = { saved }, chooseSource: ((Card) -> Unit)? = null,
    restore: PageRestoreState = remember { PageRestoreState() }) {
    val info = remember { FocusRequester() }
    var infoOpened by rememberSaveable { mutableStateOf(false) }
    val returnToInfo = remember { infoOpened }
    val entryEpoch = remember { focusEpoch }
    LaunchedEffect(Unit) { infoOpened = false }
    org.viptv.app.components.TvRequestedFocus(if (returnToInfo && focusEpoch == entryEpoch) info else first, focusEpoch, requestFocus)
    var presented by remember { mutableStateOf(card) }
    val presentedSaved = isSaved(presented)
    fun Modifier.anchor(key: String, index: Int) = pageAnchor(restore, key, index, target = (restore.lastKey ?: "play") == key)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = maxWidth / 1920.dp
        SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
            fun px(value: Float) = (value * scale * density).roundToInt()
            val boxHeight = minOf(px(800f), constraints.maxHeight)
            val start = px(96f)
            val bottomPad = px(16f)
            val topClear = px(132f)
            val contentWidth = px(1100f)
            val summaryGap = px(28f)
            val failureGap = px(40f)
            val actions = subcompose("actions") {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp * scale)) {
                    // The hero's leading edge dead-ends Left: geometric search would otherwise reach the profile avatar in the nav.
                    val playModifier = Modifier.anchor("play", 0).widthIn(min = 220.dp * scale).heightIn(min = 72.dp * scale)
                        .focusProperties { if (down != null) this.down = down; left = FocusRequester.Cancel }
                        .tvHold(enabled = chooseSource != null, onHold = { chooseSource?.invoke(presented) })
                    TvAction(playModifier, scale, ring = false,
                        primary = true, requester = first, activate = { play(presented) }, contentPadding = PaddingValues(horizontal = 28.dp * scale)) {
                        if (presented.isPlayPending()) PendingActionSpinner(Modifier.size(24.dp * scale), size = 24.dp * scale, strokeWidth = 3.dp * scale, color = it)
                        else Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size(24.dp * scale), it)
                        Spacer(Modifier.width(12.dp * scale))
                        Text("Play", color = it, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                    }
                    val mutations = LocalPendingMutation.current
                    val target = saveTarget(presented)
                    val retry = mutations.canRetry(target)
                    // One control through every state, so the remote stays on it.
                    TvAction(Modifier.anchor("save", 1).then(if (retry) Modifier.heightIn(min = 72.dp * scale) else Modifier.size(72.dp * scale))
                        .focusProperties { if (down != null) this.down = down }.then(if (retry) Modifier else Modifier.saveActionName(presentedSaved)),
                        scale, round = !retry, ring = false, activate = { if (retry) mutations.retry(target) else save(presented) },
                        contentPadding = PaddingValues(horizontal = if (retry) TvRetryPadding * scale else 0.dp)) {
                        if (retry) TvRetryLabel(it, scale)
                        else if (mutations.isPending(target)) MutationSpinner(30.dp, scale = scale, strokeWidth = 3.dp)
                        else Icon(if (presentedSaved) Lucide.Check else Lucide.Plus, null, Modifier.size(30.dp * scale), it)
                    }
                    TvAction(Modifier.anchor("info", 2).size(72.dp * scale).focusProperties { if (down != null) this.down = down }, scale, round = true, ring = false,
                        requester = info, activate = { infoOpened = true; open(presented) }) { Icon(Lucide.Info, "More info", Modifier.size(30.dp * scale), it) }
                }
            }.first().measure(Constraints(maxWidth = maxOf(0, constraints.maxWidth - start), maxHeight = Constraints.Infinity))
            val failure = subcompose("failure") {
                MutationFailure(saveTarget(presented), Modifier.padding(top = 10.dp * scale).width(1100.dp * scale), scale = scale * 1.7f, retry = false)
            }.firstOrNull()?.measure(Constraints(maxWidth = contentWidth, maxHeight = Constraints.Infinity))
            val failureHeight = failure?.height ?: 0
            val indicator = progress?.let { value ->
                subcompose("indicators") { HeroIndicators(indicators, selected, value, Modifier, scale, animated = false) }
                    .first().measure(Constraints(maxWidth = contentWidth, maxHeight = Constraints.Infinity))
            }
            val indicatorHeight = indicator?.height ?: 0
            val availableBottom = boxHeight - bottomPad
            val summaryLimit = (availableBottom - topClear - summaryGap - actions.height - failureHeight - failureGap - indicatorHeight).coerceAtLeast(0)
            val summary = subcompose("summary") {
                org.viptv.app.components.FadeThrough(card, Modifier.width(1100.dp * scale), contentKey = { it.identity }) {
                    SideEffect { presented = it }
                    TvHeroSummary(it, scale)
                }
            }.first().measure(Constraints(maxWidth = contentWidth, maxHeight = summaryLimit))
            val total = summary.height + summaryGap + actions.height + failureHeight + failureGap + indicatorHeight
            val top = (availableBottom - total).coerceAtLeast(0)
            layout(constraints.maxWidth, boxHeight) {
                var y = top
                summary.placeRelative(start, y)
                y += summary.height + summaryGap
                actions.placeRelative(start, y)
                y += actions.height
                if (failure != null) { failure.placeRelative(start, y); y += failureHeight }
                y += failureGap
                indicator?.placeRelative(start, y)
            }
        }
    }
}
