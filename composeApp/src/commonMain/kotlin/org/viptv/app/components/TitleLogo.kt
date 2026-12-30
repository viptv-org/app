package org.viptv.app.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import coil3.SingletonImageLoader
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import org.viptv.app.images.cachedLogoPainter
import org.viptv.app.images.isBlankLogo
import org.viptv.app.images.rememberLogoRequest

internal const val TITLE_LOGO_TAG = "title-logo"

// The text title stays drawn until a readable logo has decoded; a dead link or an unreadable logo never blanks it.
@Composable
internal fun TitleLogo(
    logo: String?,
    title: String,
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.CenterStart,
    logoModifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    logoAlignment: Alignment = Alignment.CenterStart,
    logoKeepsItsShape: Boolean = false,
    titleContent: @Composable BoxScope.() -> Unit,
) {
    val context = LocalPlatformContext.current
    val loader = SingletonImageLoader.get(context)
    val normalizedLogo = logo?.takeIf { it.isNotBlank() }
    val cachedPainter = remember(context, loader, normalizedLogo) { cachedLogoPainter(context, normalizedLogo) }
    val request = if (normalizedLogo != null && cachedPainter == null) rememberLogoRequest(normalizedLogo) else null
    val asyncPainter = if (request == null) null else rememberAsyncImagePainter(request)
    val loadedPainter = cachedPainter ?: (asyncPainter?.state?.collectAsState()?.value as? AsyncImagePainter.State.Success)?.painter
    val activePainter: Painter? = loadedPainter?.takeUnless { it.isBlankLogo }
    val ready = normalizedLogo != null && activePainter != null
    val intrinsic = activePainter?.intrinsicSize ?: Size.Unspecified
    val logoRatio = intrinsic.takeIf { it.width.isFinite() && it.width > 0f && it.height.isFinite() && it.height > 0f }?.let { it.width / it.height }
    val spec = motionSpec<Float>(tween(Motion.arrive, easing = Motion.standard))
    val logoAlpha = animateFloatAsState(if (ready) 1f else 0f, spec, label = "TitleLogo logo")
    val opaque by remember(logoAlpha) { derivedStateOf { logoAlpha.value >= 1f } }
    Box(modifier.testTag(TITLE_LOGO_TAG), contentAlignment = contentAlignment) {
        Box(Modifier.graphicsLayer { alpha = 1f - logoAlpha.value }) { titleContent() }
        val painter = loadedPainter ?: asyncPainter
        if (painter != null) {
            val sized = if (logoKeepsItsShape && logoRatio != null) logoModifier.aspectRatio(logoRatio) else logoModifier
            val drawn = if (opaque) sized else sized.graphicsLayer { alpha = logoAlpha.value }
            Image(painter, title, drawn, contentScale = contentScale, alignment = logoAlignment)
        }
    }
}