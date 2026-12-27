package org.viptv.app.cast

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.viptv.app.components.pointerClickable
import org.viptv.app.player.LocalPlayerAirPlay
import org.viptv.app.theme.Palette

internal class CastUi(val state: CastState, val controller: CastController, val channel: (String) -> Unit = {})

internal val LocalCast = staticCompositionLocalOf<CastUi?> { null }

internal enum class CastButtonStyle { Header, Player, TitleBar }

private fun castVector(name: String, vararg paths: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        paths.forEach { addPath(addPathNodes(it), fill = SolidColor(Color.White)) }
    }.build()

private const val CastFrame = "M21,3H3C1.9,3 1,3.9 1,5v3h2V5h18v14h-7v2h7c1.1,0 2,-0.9 2,-2V5C23,3.9 22.1,3 21,3z"
private const val CastSmall = "M1,18v3h3C4,19.34 2.66,18 1,18z"
private const val CastMiddle = "M1,14v2c2.76,0 5,2.24 5,5h2C8,17.13 4.87,14 1,14z"
private const val CastLarge = "M1,10v2c4.97,0 9,4.03 9,9h2C12,14.92 7.07,10 1,10z"
private const val CastFill = "M19,7H5v1.63c3.96,1.28 7.09,4.41 8.37,8.37H19V7z"
private const val AirPlayScreen = "M21,3H3C1.9,3 1,3.9 1,5v12c0,1.1 0.9,2 2,2h4v-2H3V5h18v12h-4v2h4c1.1,0 2,-0.9 2,-2V5C23,3.9 22.1,3 21,3z"
private const val AirPlayTriangle = "M6,22h12l-6,-6z"

internal val CastGlyph: ImageVector by lazy { castVector("Cast", CastFrame, CastSmall, CastMiddle, CastLarge) }
internal val CastConnectedGlyph: ImageVector by lazy { castVector("CastConnected", CastFrame, CastSmall, CastMiddle, CastLarge, CastFill) }
internal val AirPlayGlyph: ImageVector by lazy { castVector("AirPlay", AirPlayScreen, AirPlayTriangle) }
private val CastFrameGlyph: ImageVector by lazy { castVector("CastFrame", CastFrame) }
private val CastArcGlyphs: List<ImageVector> by lazy {
    listOf(CastSmall, CastMiddle, CastLarge).mapIndexed { index, path -> castVector("CastArc$index", path) }
}

@Composable
internal fun CastButton(style: CastButtonStyle, modifier: Modifier = Modifier, tint: Color = Palette.text) {
    val cast = LocalCast.current
    val link = cast?.state?.link ?: CastLink.None
    val airPlay = LocalPlayerAirPlay.current
    val glyph = if (style == CastButtonStyle.Header) 20.dp else 24.dp
    val surface = Modifier.size(if (style == CastButtonStyle.TitleBar) 40.dp else 44.dp).clip(CircleShape)
        .then(if (style == CastButtonStyle.Header) Modifier.background(Palette.surface) else Modifier)
    when {
        cast != null && link != CastLink.None -> {
            val label = link.accessibleName
            Box(modifier.then(surface)
                .pointerClickable(role = Role.Button, shape = CircleShape, hover = null) { cast.controller.choose() }
                .semantics { contentDescription = label },
                contentAlignment = Alignment.Center) {
                when (link) {
                    is CastLink.Connecting -> ConnectingGlyph(glyph, tint)
                    is CastLink.Connected -> Icon(CastConnectedGlyph, null, Modifier.size(glyph), tint = tint)
                    else -> Icon(CastGlyph, null, Modifier.size(glyph), tint = tint)
                }
            }
        }
        airPlay?.available == true -> {
            Box(modifier.then(surface)
                .then(if (airPlay.active) Modifier.background(Palette.accent.copy(alpha = 0.16f)) else Modifier)
                .pointerClickable(role = Role.Button, shape = CircleShape, hover = null) { airPlay.choose() }
                .semantics { contentDescription = "AirPlay"; selected = airPlay.active },
                contentAlignment = Alignment.Center) {
                Icon(AirPlayGlyph, null, Modifier.size(glyph), tint = if (airPlay.active) Palette.accent else tint)
            }
        }
    }
}

@Composable
private fun ConnectingGlyph(size: androidx.compose.ui.unit.Dp, tint: Color) {
    val step by rememberInfiniteTransition(label = "cast connecting").animateFloat(0f, 3f,
        infiniteRepeatable(tween(1_200, easing = LinearEasing)), label = "cast arcs")
    Box {
        Icon(CastFrameGlyph, null, Modifier.size(size), tint = tint)
        CastArcGlyphs.forEachIndexed { index, arc ->
            Icon(arc, null, Modifier.size(size).alpha(if (index <= step.toInt()) 1f else 0.3f), tint = tint)
        }
    }
}
