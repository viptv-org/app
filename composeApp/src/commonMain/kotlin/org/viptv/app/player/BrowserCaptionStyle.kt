package org.viptv.app.player

import org.viptv.app.connection.ProfilePreferences
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// Only validated numeric/hex values enter the video-scoped ::cue rule.
internal fun browserCaptionDeclarations(preferences: ProfilePreferences, scale: Float): String = buildString {
    val size = scale.takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f
    if (size != 1f) append("font-size:${size * 5}vh;")
    val text = captionTextArgb(preferences.subtitle_text_color)
    if (text != CAPTION_WHITE) append("color:${captionCssColour(text)};")
    // The browser draws its own cue box unless the rule cancels it.
    append(when (val backing = captionBacking(preferences.subtitle_background_color)) {
        is CaptionBacking.Box -> "background-color:${captionCssColour(backing.argb)};"
        CaptionBacking.Outline -> "background-color:transparent;text-shadow:$browserCaptionOutline;"
    })
}

// ::cue accepts no text stroke, so the outline is a ring of unblurred shadows.
private val browserCaptionOutline = (0 until 16).joinToString(",") { step ->
    val angle = 2 * PI * step / 16
    fun em(value: Double) = "${(value * CAPTION_OUTLINE_EM * 10_000).roundToInt() / 10_000.0}em"
    "${em(cos(angle))} ${em(sin(angle))} 0 #000"
}

internal fun providerCueLine(scale: Float): Int {
    val size = scale.takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f
    return -1 - (4 / size).roundToInt()
}
