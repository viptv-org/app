package org.viptv.app.player.mpv

import org.viptv.app.player.CAPTION_SHADOW_EM
import org.viptv.app.player.CaptionEdge
import org.viptv.app.player.CaptionLook
import org.viptv.app.player.captionRise
import kotlin.math.roundToInt

// libmpv sizes subtitles on a 720-line screen, and its margin grows with the text.
private const val SCREEN = 720f
private const val FONT_SIZE = 38f
private const val OUTLINE = 1.65f
private const val MARGIN = 34f

/** Everything libmpv draws a look with; [covered] is the share of the player the controls take. */
internal fun mpvCaptionOptions(look: CaptionLook, covered: Float = 0f): Map<String, String> {
    val drawn = look.drawn()
    val box = drawn.box
    val shadow = drawn.edge == CaptionEdge.Shadow
    val margin = captionRise(MARGIN * look.scale / SCREEN, look.lift, covered) - covered
    return linkedMapOf(
        "sub-scale" to look.scale.toString(),
        "sub-color" to mpvSubtitleColour(look.text),
        "sub-ass-override" to if (look.replacesAuthoredColours) "force" else "scale",
        "sub-back-color" to mpvSubtitleColour(box ?: if (shadow) 0xFF000000.toInt() else 0),
        // libass draws no box unless its border style says so, and None has to say it too.
        "sub-border-style" to if (box != null) "background-box" else "outline-and-shadow",
        "sub-border-size" to (if (drawn.edge == CaptionEdge.Outline) OUTLINE else 0f).toString(),
        "sub-shadow-offset" to (if (shadow) FONT_SIZE * CAPTION_SHADOW_EM else 0f).toString(),
        // The margin moves text without a place of its own; the position moves scripts and pictures too.
        "sub-pos" to ((1 - covered) * 100).toString(),
        "sub-margin-y" to (margin * SCREEN / look.scale).roundToInt().coerceAtLeast(0).toString(),
    )
}
