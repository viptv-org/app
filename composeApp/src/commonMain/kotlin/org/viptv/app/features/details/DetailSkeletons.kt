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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.Button
import org.viptv.app.components.Motion
import org.viptv.app.components.PageMessage
import org.viptv.app.components.TvAction
import org.viptv.app.components.motionSpec
import org.viptv.app.theme.Palette

internal const val DetailTryAgain = "Try again"
internal const val DetailGoBack = "Go back"
internal const val DetailUnavailableTitle = "This title couldn’t load"

@Composable
internal fun rememberContentReveal(loaded: Boolean): State<Float> {
    val alpha = remember { Animatable(if (loaded) 1f else 0f) }
    val arrive = motionSpec<Float>(tween(Motion.arrive, easing = Motion.standard))
    LaunchedEffect(loaded, arrive) { if (loaded) alpha.animateTo(1f, arrive) else alpha.snapTo(0f) }
    return alpha.asState()
}

@Composable
internal fun DetailPlaceholder(modifier: Modifier) {
    Box(modifier.background(Palette.raised, RoundedCornerShape(8.dp)))
}

@Composable
internal fun DetailBelowSkeleton(phone: Boolean, desktop: Boolean) {
    Column(Modifier.semantics { contentDescription = "Loading title details" }, verticalArrangement = Arrangement.spacedBy(if (phone) 18.dp else 24.dp)) {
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
internal fun DetailInlineFailure(error: String?, retry: (() -> Unit)?, modifier: Modifier = Modifier,
    television: Boolean = false, scale: Float = 1f, retryFocus: FocusRequester? = null) {
    if (television) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(20.dp * scale)) {
            error?.let { Text(it, color = Palette.danger, fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp) }
            retry?.let { again ->
                TvAction(Modifier.heightIn(min = 72.dp * scale).widthIn(min = 260.dp * scale), scale, primary = true,
                    requester = retryFocus, activate = again, cornerRadius = 36.dp * scale,
                    contentPadding = PaddingValues(horizontal = 34.dp * scale)) { tint ->
                    Text(DetailTryAgain, color = tint, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        return
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        error?.let { Text(it, color = Palette.danger) }
        retry?.let { again -> Button(onClick = again) { Text(DetailTryAgain) } }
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
            Text(error ?: "The provider didn’t return this title’s details.", color = Palette.secondary)
            Spacer(Modifier.height(20.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                retry?.let { again -> Button(onClick = again) { Text(DetailTryAgain) } }
                back?.let { leave -> Button(onClick = leave) { Text(DetailGoBack) } }
            }
        }
    }
}

@Composable
private fun TvDetailUnavailable(error: String?, back: (() -> Unit)?, retry: (() -> Unit)?) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { repeat(30) { if (runCatching { focus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect; withFrameNanos { } } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val s = maxWidth / 1920.dp
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp * s)) {
            Text(DetailUnavailableTitle, fontSize = (40 * s).sp, fontWeight = FontWeight.Bold)
            Text(error ?: "The provider didn’t return this title’s details.", color = Palette.secondary,
                fontSize = (24 * s).sp, lineHeight = (34 * s).sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.widthIn(max = 900.dp * s))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp * s)) {
                retry?.let { again ->
                    TvAction(Modifier.height(72.dp * s).width(300.dp * s), s, primary = true, ring = false,
                        requester = focus, activate = again, contentPadding = PaddingValues(horizontal = 24.dp * s)) {
                        Text(DetailTryAgain, color = it, fontSize = (24 * s).sp, fontWeight = FontWeight.Bold)
                    }
                }
                back?.let { leave ->
                    TvAction(Modifier.height(72.dp * s).width(300.dp * s), s, primary = retry == null, ring = false,
                        requester = if (retry == null) focus else null, activate = leave, contentPadding = PaddingValues(horizontal = 24.dp * s)) {
                        Text(DetailGoBack, color = it, fontSize = (24 * s).sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
internal fun TvDetailBelowSkeleton(scale: Float) {
    Column(Modifier.fillMaxWidth().padding(top = 32.dp * scale)) {
        DetailPlaceholder(Modifier.padding(start = 96.dp * scale).width(420.dp * scale).height(32.dp * scale))
        Row(Modifier.padding(start = 96.dp * scale, top = 24.dp * scale), horizontalArrangement = Arrangement.spacedBy(24.dp * scale)) {
            repeat(2) {
                Column {
                    DetailPlaceholder(Modifier.width(448.dp * scale).aspectRatio(16f / 9))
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
