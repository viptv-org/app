package org.viptv.app.player

import android.graphics.Color
import android.graphics.Paint
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import androidx.media3.common.text.Cue
import androidx.media3.common.text.LanguageFeatureSpan
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import org.viptv.app.connection.ProfilePreferences

// One style source for PlayerView's own subtitle view and the sidecar layers bound beside it.
@UnstableApi
internal class Media3CaptionStyle(preferences: ProfilePreferences) {
    private var preferences = preferences
    private val layers = mutableSetOf<SubtitleView>()
    private val outline = CaptionOutlineSpan()

    var scale = preferences.subtitle_font_scale.toFloat().takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f
        private set

    fun attach(view: SubtitleView?) {
        if (view == null) return
        layers += view
        apply(view)
    }

    fun detach(view: SubtitleView?) {
        if (view != null) layers -= view
    }

    // Every subtitle path draws through this, so simultaneous cues never cover each other and none misses its outline.
    fun show(view: SubtitleView, cues: List<Cue>) = view.setCues(stackedCues(cues).map(outline::over))

    fun size(value: Float) {
        scale = value.takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f
        layers.forEach { apply(it) }
    }

    fun background(value: String?) {
        preferences = preferences.copy(subtitle_background_color = value ?: CAPTION_NO_BOX)
        layers.forEach { apply(it) }
    }

    private fun apply(view: SubtitleView) {
        val text = captionTextArgb(preferences.subtitle_text_color)
        val backing = captionBacking(preferences.subtitle_background_color)
        val (box, edge) = when (backing) {
            is CaptionBacking.Box -> backing.argb to CaptionStyleCompat.EDGE_TYPE_NONE
            CaptionBacking.Outline -> Color.TRANSPARENT to CaptionStyleCompat.EDGE_TYPE_OUTLINE
        }
        outline.enabled = backing == CaptionBacking.Outline
        // Defaults keep authored ASS/WebVTT styling; explicit colours override embedded ones and positioning stays with each cue.
        view.setApplyEmbeddedStyles(text == CAPTION_WHITE && backing == CaptionBacking.Outline)
        view.setApplyEmbeddedFontSizes(scale == 1f)
        view.setStyle(CaptionStyleCompat(text, box, Color.TRANSPARENT, edge, Color.BLACK, null))
        view.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * scale)
    }
}

// Media3 strokes 2 dp at every text size and paints a cue's own background over that stroke.
// LanguageFeatureSpan keeps the span on the cue when Media3 strips embedded styles.
@UnstableApi
private class CaptionOutlineSpan : CharacterStyle(), LanguageFeatureSpan {
    var enabled = true

    fun over(cue: Cue): Cue {
        val text = cue.text?.takeIf { it.isNotEmpty() } ?: return cue
        val outlined = SpannableStringBuilder(text)
        outlined.setSpan(this, 0, outlined.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return cue.buildUpon().setText(outlined).build()
    }

    override fun updateDrawState(paint: TextPaint) {
        if (!enabled) return
        if (paint.style == Paint.Style.FILL_AND_STROKE) paint.strokeWidth = paint.textSize * CAPTION_OUTLINE_EM * 2
        else paint.bgColor = Color.TRANSPARENT
    }
}
