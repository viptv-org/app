package org.viptv.app.features.home

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.FadeThrough
import org.viptv.app.components.PageRestoreState
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvNavigationHeight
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
import org.viptv.engine.wire.Card

@Composable
internal fun TvHero(card: Card, open: (Card) -> Unit, play: (Card) -> Unit, first: FocusRequester? = null,
    down: FocusRequester? = null, carousel: HeroCarousel? = null, focusEpoch: () -> Int = { 0 }, requestFocus: () -> Boolean = { false },
    save: (Card) -> Unit = {}, saved: Boolean = false, isSaved: (Card) -> Boolean = { saved }, chooseSource: ((Card) -> Unit)? = null,
    restore: PageRestoreState = remember { PageRestoreState() }, room: Dp = Dp.Infinity,
    fade: Modifier = Modifier) {
    val info = remember { FocusRequester() }
    var infoOpened by rememberSaveable { mutableStateOf(false) }
    val returnToInfo = remember { infoOpened }
    LaunchedEffect(Unit) { infoOpened = false }
    TvHeroEntry(first, info, returnToInfo, focusEpoch, requestFocus)
    var presented by remember { mutableStateOf(card) }
    val presentedSaved = isSaved(presented)
    val target = saveTarget(presented)
    fun Modifier.anchor(key: String, index: Int) = pageAnchor(restore, key, index, target = (restore.lastKey ?: "play") == key)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = maxWidth / 1920.dp
        val height = minOf(800.dp * scale, room)
        // Bottom-anchored: a larger font must grow the copy up into the artwork, not down into the shelves below the billboard.
        Box(Modifier.fillMaxWidth().heightIn(min = height)) {
            // Keep the margins inside the fade layer for the focused button's shadow.
            Column(Modifier.align(Alignment.BottomStart).then(fade).padding(start = 96.dp * scale, bottom = 62.dp * scale)
                .heightIn(max = (height - (TvNavigationHeight + 62.dp) * scale).coerceAtLeast(0.dp))) {
                FadeThrough(card, Modifier.width(840.dp * scale).weight(1f, fill = false), contentKey = { it.identity }) {
                    SideEffect { presented = it }
                    TvHeroSummary(it, scale)
                }
                Spacer(Modifier.height(34.dp * scale))
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp * scale)) {
                    // The hero's leading edge dead-ends Left: geometric search would otherwise reach the profile avatar in the nav.
                    val playModifier = Modifier.anchor("play", 0).widthIn(min = 208.dp * scale).heightIn(min = 76.dp * scale)
                        .focusProperties { if (down != null) this.down = down; left = FocusRequester.Cancel }
                        .tvHold(enabled = chooseSource != null, onHold = { chooseSource?.invoke(presented) })
                    TvAction(playModifier, scale,
                        primary = true, round = true, requester = first, activate = { play(presented) }, contentPadding = PaddingValues(horizontal = 28.dp * scale)) {
                        if (presented.isPlayPending()) PendingActionSpinner(Modifier.size(28.dp * scale).padding(2.dp * scale), size = 24.dp * scale, strokeWidth = 3.dp * scale, color = it)
                        else Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size(28.dp * scale), it)
                        Spacer(Modifier.width(12.dp * scale))
                        Text("Play", color = it, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                    }
                    val mutations = LocalPendingMutation.current
                    val retry = mutations.canRetry(target)
                    // One control through every state, so the remote stays on it.
                    TvAction(Modifier.anchor("save", 1).heightIn(min = 76.dp * scale).widthIn(min = 174.dp * scale)
                        .focusProperties { if (down != null) this.down = down }.then(if (retry) Modifier else Modifier.saveActionName(presentedSaved)),
                        scale, round = true, activate = { if (retry) mutations.retry(target) else save(presented) },
                        contentPadding = PaddingValues(horizontal = if (retry) TvRetryPadding * scale else 24.dp * scale)) {
                        if (retry) TvRetryLabel(it, scale)
                        else {
                            if (mutations.isPending(target)) MutationSpinner(30.dp, scale = scale, strokeWidth = 3.dp)
                            else Icon(if (presentedSaved) Lucide.Check else Lucide.Plus, null, Modifier.size(30.dp * scale), it)
                            Spacer(Modifier.width(11.dp * scale))
                            Text("My List", color = it, fontSize = (25 * scale).sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    TvAction(Modifier.anchor("info", 2).size(76.dp * scale).focusProperties { if (down != null) this.down = down }, scale, round = true,
                        requester = info, activate = { infoOpened = true; open(presented) }) { Icon(Lucide.Info, "More info", Modifier.size(30.dp * scale), it) }
                }
                MutationFailure(target, Modifier.padding(top = 10.dp * scale).width(840.dp * scale), scale = scale * 1.7f, retry = false)
            }
            if (carousel != null) PremierePreviews(carousel, scale,
                Modifier.align(Alignment.BottomEnd).padding(end = 96.dp * scale, bottom = 62.dp * scale).then(fade))
        }
    }
}

@Composable
private fun TvHeroEntry(first: FocusRequester?, info: FocusRequester, returnToInfo: Boolean,
    focusEpoch: () -> Int, requestFocus: () -> Boolean) {
    val epoch = focusEpoch()
    val entryEpoch = remember { epoch }
    org.viptv.app.components.TvRequestedFocus(if (returnToInfo && epoch == entryEpoch) info else first, epoch, requestFocus())
}
