package org.viptv.app.player

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// Only validated numeric/hex values enter the video-scoped ::cue rule.
internal fun browserCaptionDeclarations(look: CaptionLook): String = buildString {
    if (look.scale != 1f) append("font-size:${look.scale * 5}vh;")
    if (look.text != CAPTION_WHITE) append("color:${captionCssColour(look.text)};")
    // The browser draws its own cue box unless the rule cancels it.
    append("background-color:${look.box?.let(::captionCssColour) ?: "transparent"};")
    when (look.edge) {
        CaptionEdge.Outline -> append("text-shadow:$browserCaptionOutline;")
        CaptionEdge.Shadow -> append("text-shadow:${CAPTION_SHADOW_EM}em ${CAPTION_SHADOW_EM}em ${CAPTION_SHADOW_EM}em #000;")
        CaptionEdge.None -> Unit
    }
}

// ::cue accepts no text stroke, so the outline is a ring of unblurred shadows.
private val browserCaptionOutline = (0 until 16).joinToString(",") { step ->
    val angle = 2 * PI * step / 16
    fun em(value: Double) = "${(value * CAPTION_OUTLINE_EM * 10_000).roundToInt() / 10_000.0}em"
    "${em(cos(angle))} ${em(sin(angle))} 0 #000"
}

// A cue line is the 5 vh text of ::cue at a normal line height.
private const val BROWSER_CUE_LINE = .05f * 1.2f

/** The snapped line, counted from the bottom, of cues whose file gives them no place of their own. */
internal fun browserCueLine(look: CaptionLook, covered: Float): Int {
    val line = BROWSER_CUE_LINE * look.scale
    val rest = (4 / look.scale).roundToInt()
    val lifted = rest + (look.lift / line).roundToInt()
    val clear = ceil(covered / line).toInt()
    return -1 - maxOf(lifted, clear).coerceAtMost(maxOf(rest, (.5f / line).toInt()))
}
