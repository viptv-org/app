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

// One style source for PlayerView's own subtitle view and the sidecar layers bound beside it.
@UnstableApi
internal class Media3CaptionStyle(look: CaptionLook) {
    private class Layer(var place: SubtitlePlace? = null, var cues: List<Cue> = emptyList())
    private val layers = mutableMapOf<SubtitleView, Layer>()
    private val edge = CaptionEdgeSpan(look.edge)

    var look = look
        private set

    fun attach(view: SubtitleView?) {
        if (view == null) return
        layers.getOrPut(view, ::Layer)
        apply(view)
    }

    fun detach(view: SubtitleView?) { if (view != null) layers -= view }

    fun show(next: CaptionLook) {
        if (next == look) return
        look = next
        edge.edge = next.edge
        layers.keys.forEach(::apply)
    }

    // Every subtitle path draws through this, so simultaneous cues never cover each other and none misses its edge.
    fun show(view: SubtitleView, cues: List<Cue>) {
        val drawn = stackedCues(cues).map(edge::over)
        val layer = layers[view]
        layer?.cues = drawn
        view.setCues(layer?.place?.let { place -> drawn.map(place::keepPicture) } ?: drawn)
    }

    fun place(view: SubtitleView, place: SubtitlePlace) {
        val layer = layers[view] ?: return
        if (layer.place == place) return
        layer.place = place
        view.setPadding(place.left, place.top, place.right, place.bottom)
        view.setBottomPaddingFraction(place.textBottom)
        size(view)
        if (layer.cues.any { it.bitmap != null }) view.setCues(layer.cues.map(place::keepPicture))
    }

    private fun apply(view: SubtitleView) {
        // Defaults keep authored ASS/WebVTT styling; explicit colours override embedded ones and positioning stays with each cue.
        view.setApplyEmbeddedStyles(!look.replacesAuthoredColours)
        view.setApplyEmbeddedFontSizes(look.scale == 1f)
        view.setStyle(CaptionStyleCompat(look.text, look.box ?: Color.TRANSPARENT, Color.TRANSPARENT,
            if (look.edge == CaptionEdge.None) CaptionStyleCompat.EDGE_TYPE_NONE else CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, null))
        size(view)
    }

    // Media3 measures text against the padded view, and the controls must not shrink it.
    private fun size(view: SubtitleView) =
        view.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * look.scale * (layers[view]?.place?.textStretch ?: 1f))
}

// Media3 paints an outlined cue twice, its box and stroke first and then its text, with 2 dp of edge at every text size.
// LanguageFeatureSpan keeps the span on the cue when Media3 strips embedded styles.
@UnstableApi
private class CaptionEdgeSpan(var edge: CaptionEdge) : CharacterStyle(), LanguageFeatureSpan {
    fun over(cue: Cue): Cue {
        val text = cue.text?.takeIf { it.isNotEmpty() } ?: return cue
        val edged = SpannableStringBuilder(text)
        edged.setSpan(this, 0, edged.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return cue.buildUpon().setText(edged).build()
    }

    override fun updateDrawState(paint: TextPaint) {
        if (edge == CaptionEdge.None) return
        val under = paint.style == Paint.Style.FILL_AND_STROKE
        if (!under) paint.bgColor = Color.TRANSPARENT
        if (edge == CaptionEdge.Outline) { if (under) paint.strokeWidth = paint.textSize * CAPTION_OUTLINE_EM * 2 }
        else if (under) { paint.color = Color.TRANSPARENT; paint.strokeWidth = 0f }
        else (paint.textSize * CAPTION_SHADOW_EM).let { paint.setShadowLayer(it, it, it, Color.BLACK) }
    }
}
