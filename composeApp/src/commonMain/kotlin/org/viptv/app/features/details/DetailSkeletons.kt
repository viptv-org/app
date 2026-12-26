package org.viptv.app.features.details

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.Button
import org.viptv.app.components.LOADING_PLACEHOLDER_TAG
import org.viptv.app.components.LOAD_RETRY
import org.viptv.app.components.Motion
import org.viptv.app.components.PageMessage
import org.viptv.app.components.TvFailureAction
import org.viptv.app.components.TvFailureMessage
import org.viptv.app.components.TvLoadFailure
import org.viptv.app.components.TvStandInTile
import org.viptv.app.components.motionSpec
import org.viptv.app.components.requestPlacedFocus
import org.viptv.app.theme.Palette

internal const val DetailGoBack = "Go back"
internal const val DetailLoading = "Loading title details"
internal const val NoEpisodesFound = "No episodes found."
internal const val DetailUnavailableTitle = "This title couldn’t load"
private const val DetailUnavailableMessage = "The provider didn’t return this title’s details."

@Composable
internal fun rememberContentReveal(loaded: Boolean): State<Float> {
    val alpha = remember { Animatable(if (loaded) 1f else 0f) }
    val arrive = motionSpec<Float>(tween(Motion.arrive, easing = Motion.standard))
    LaunchedEffect(loaded, arrive) { if (loaded) alpha.animateTo(1f, arrive) else alpha.snapTo(0f) }
    return alpha.asState()
}

@Composable
internal fun DetailPlaceholder(modifier: Modifier) {
    Box(modifier.testTag(LOADING_PLACEHOLDER_TAG).background(Palette.raised, RoundedCornerShape(8.dp)))
}

@Composable
internal fun DetailBelowSkeleton(phone: Boolean, desktop: Boolean) {
    Column(Modifier.semantics { contentDescription = DetailLoading }, verticalArrangement = Arrangement.spacedBy(if (phone) 18.dp else 24.dp)) {
        repeat(3) { DetailPlaceholder(Modifier.fillMaxWidth(0.85f).height(18.dp)) }
        Spacer(Modifier.height(8.dp))
        DetailPlaceholder(Modifier.width(220.dp).height(26.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(if (phone) 2 else 4) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    DetailPlaceholder(Modifier.fillMaxWidth().aspectRatio(if (desktop) 16f / 6.4f else 2f / 3))
                    DetailPlaceholder(Modifier.fillMaxWidth(0.7f).height(14.dp))
                }
            }
        }
    }
}

@Composable
internal fun DetailTextSkeleton(lines: Int) {
    val line = with(LocalDensity.current) { 22.sp.toDp() }
    Column(Modifier.fillMaxWidth()) {
        repeat(lines) { index ->
            Box(Modifier.fillMaxWidth().height(line), contentAlignment = Alignment.CenterStart) {
                DetailPlaceholder(Modifier.fillMaxWidth(if (index == lines - 1) .6f else .95f).height(14.dp))
            }
        }
    }
}

@Composable
internal fun RelatedSkeleton(modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth().semantics { contentDescription = DetailLoading }) {
        val poster = 160.dp
        val gap = 14.dp
        val fitting = ((maxWidth + gap) / (poster + gap)).toInt().coerceAtLeast(1)
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            DetailPlaceholder(Modifier.width(180.dp).height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                repeat(fitting) {
                    Column(Modifier.width(poster), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        DetailPlaceholder(Modifier.fillMaxWidth().aspectRatio(2f / 3))
                        DetailPlaceholder(Modifier.fillMaxWidth(.8f).height(18.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun SeasonPickerSkeleton() {
    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        DetailPlaceholder(Modifier.width(92.dp).height(24.dp))
        DetailPlaceholder(Modifier.width(112.dp).height(34.dp))
    }
}

@Composable
internal fun EpisodeCardSkeleton() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DetailPlaceholder(Modifier.width(176.dp).aspectRatio(16f / 9))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DetailPlaceholder(Modifier.fillMaxWidth(.7f).height(16.dp))
                DetailPlaceholder(Modifier.fillMaxWidth(.35f).height(13.dp))
            }
        }
        DetailPlaceholder(Modifier.padding(vertical = 3.dp).fillMaxWidth(.9f).height(13.dp))
    }
}

@Composable
internal fun DetailInlineFailure(error: String?, retry: (() -> Unit)?, modifier: Modifier = Modifier,
    television: Boolean = false, scale: Float = 1f, requester: FocusRequester? = null, centered: Boolean = false) {
    if (television) {
        TvLoadFailure(error, retry, scale, modifier, requester = requester)
        return
    }
    Column(modifier, horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        error?.let { Text(it, color = Palette.danger, textAlign = if (centered) TextAlign.Center else TextAlign.Start) }
        retry?.let { again -> Button(onClick = again) { Text(LOAD_RETRY) } }
    }
}

@Composable
internal fun DetailUnavailable(error: String?, back: (() -> Unit)?, retry: (() -> Unit)?, television: Boolean = false) {
    if (television) {
        TvDetailUnavailable(error, back, retry)
        return
    }
    PageMessage(restsIn = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(DetailUnavailableTitle, style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            Text(error ?: DetailUnavailableMessage, color = Palette.secondary)
            Spacer(Modifier.height(20.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                retry?.let { again -> Button(onClick = again) { Text(LOAD_RETRY) } }
                back?.let { leave -> Button(onClick = leave) { Text(DetailGoBack) } }
            }
        }
    }
}

@Composable
private fun TvDetailUnavailable(error: String?, back: (() -> Unit)?, retry: (() -> Unit)?) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { repeat(TV_FOCUS_RETRY_FRAMES) { if (focus.requestPlacedFocus()) return@LaunchedEffect; withFrameNanos { } } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = maxWidth / 1920.dp
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp * scale)) {
            Text(DetailUnavailableTitle, fontSize = (40 * scale).sp, lineHeight = (46 * scale).sp, fontWeight = FontWeight.Bold)
            TvFailureMessage(error ?: DetailUnavailableMessage, scale, Modifier.widthIn(max = 900.dp * scale), Palette.secondary, TextAlign.Center)
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp * scale)) {
                retry?.let { TvFailureAction(LOAD_RETRY, scale, requester = focus, activate = it) }
                back?.let { TvFailureAction(DetailGoBack, scale, requester = focus.takeIf { retry == null }, activate = it) }
            }
        }
    }
}

@Composable
internal fun TvDetailBelowSkeleton(scale: Float, remote: Modifier? = null) {
    Column(Modifier.fillMaxWidth().padding(top = 32.dp * scale)) {
        DetailPlaceholder(Modifier.padding(start = 96.dp * scale).width(420.dp * scale).height(32.dp * scale))
        Row(Modifier.padding(start = 96.dp * scale, top = 24.dp * scale), horizontalArrangement = Arrangement.spacedBy(24.dp * scale)) {
            repeat(2) { index ->
                Column {
                    val still = Modifier.width(448.dp * scale).aspectRatio(16f / 9)
                    if (index == 0 && remote != null) TvStandInTile(remote.then(still), scale, 8.dp, DetailLoading) { DetailPlaceholder(Modifier.matchParentSize()) }
                    else DetailPlaceholder(still)
                    Spacer(Modifier.height(14.dp * scale))
                    DetailPlaceholder(Modifier.width(300.dp * scale).height(22.dp * scale))
                }
            }
        }
        DetailPlaceholder(Modifier.padding(start = 96.dp * scale, top = 48.dp * scale).width(300.dp * scale).height(30.dp * scale))
        Row(Modifier.padding(start = 96.dp * scale, top = 20.dp * scale), horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
            repeat(4) { DetailPlaceholder(Modifier.width(232.dp * scale).aspectRatio(2f / 3)) }
        }
    }
}
