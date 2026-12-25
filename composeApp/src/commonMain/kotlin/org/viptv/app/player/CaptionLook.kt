package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.subtitleEdge

enum class CaptionEdge { Outline, Shadow, None }

/** [box] is null without one; [lift] is a share of the player's height. */
data class CaptionLook(val scale: Float, val text: Int, val box: Int?, val edge: CaptionEdge, val lift: Float) {
    /** A chosen colour or box replaces the ones a file carries; edge and position never do. */
    val replacesAuthoredColours: Boolean get() = text != CAPTION_WHITE || box != null

    val losesShadow: Boolean get() = edge == CaptionEdge.Shadow && box != null && !captionShadowWithBox

    /** What this platform's player draws of it. */
    fun drawn(): CaptionLook = if (losesShadow) copy(edge = CaptionEdge.None) else this
}

/** libmpv draws either a shadow or a box. */
internal expect val captionShadowWithBox: Boolean

internal const val MAX_SUBTITLE_LIFT = 40

fun captionLook(preferences: ProfilePreferences): CaptionLook {
    val box = captionBox(preferences.subtitle_background_color)
    return CaptionLook(
        scale = preferences.subtitle_font_scale.toFloat().takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f,
        text = captionTextArgb(preferences.subtitle_text_color),
        box = box,
        edge = when (preferences.subtitleEdge) {
            "outline" -> CaptionEdge.Outline
            "shadow" -> CaptionEdge.Shadow
            "none" -> CaptionEdge.None
            else -> if (box == null) CaptionEdge.Outline else CaptionEdge.None
        },
        lift = (preferences.subtitle_lift ?: 0).coerceIn(0, MAX_SUBTITLE_LIFT) / 100f,
    )
}

/** The profile's look as the player shows it, changes included; null leaves a renderer on its input's preferences. */
val LocalCaptionLook = compositionLocalOf<CaptionLook?> { null }

private const val MAX_CAPTION_RISE = .5f

/**
 * Where text sits above the bottom of the player, as a share of its height: [rest] is the renderer's own place,
 * [covered] the share the controls take and [gap] the space text keeps above them.
 */
internal fun captionRise(rest: Float, lift: Float, covered: Float, gap: Float = rest): Float =
    maxOf(rest + lift, covered + gap * (1 - covered)).coerceAtMost(MAX_CAPTION_RISE)

internal fun captionCovered(playerTop: Float, playerHeight: Float, controlsTop: Float?): Float =
    if (controlsTop == null || playerHeight <= 0) 0f
    else ((playerTop + playerHeight - controlsTop) / playerHeight).coerceIn(0f, MAX_CAPTION_RISE)

/** How much of the surface that carries [modifier] the player's controls cover. */
@Stable
internal class CaptionCover(private val clearance: SubtitleClearance?) {
    private var top by mutableFloatStateOf(0f)
    private var height by mutableFloatStateOf(0f)
    val covered: Float by derivedStateOf { captionCovered(top, height, clearance?.top) }
    val modifier = Modifier.onGloballyPositioned { top = it.positionInRoot().y; height = it.size.height.toFloat() }
}

@Composable
internal fun rememberCaptionCover(): CaptionCover {
    val clearance = LocalSubtitleClearance.current
    return remember(clearance) { CaptionCover(clearance) }
}

/** The box the player last drew this session, which choosing None drops from the profile. */
@Composable
internal fun rememberShownSubtitleBox(preferences: ProfilePreferences?): String {
    var shown by remember { mutableStateOf(DEFAULT_SUBTITLE_BOX) }
    val current = preferences?.subtitle_background_color?.takeIf { captionBox(it) != null }
    SideEffect { if (current != null) shown = current }
    return current ?: shown
}

private const val DEFAULT_SUBTITLE_BOX = "#BF000000"
