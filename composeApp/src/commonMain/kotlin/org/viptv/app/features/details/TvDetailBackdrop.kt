package org.viptv.app.features.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import org.viptv.app.components.ArtFailure
import org.viptv.app.components.GoneArtwork
import org.viptv.app.components.retryAfterFailure
import org.viptv.app.features.home.BufferedArtwork
import org.viptv.app.theme.Palette
import org.viptv.app.theme.Scrim
import org.viptv.engine.wire.Card

internal const val TV_DETAIL_BACKDROP_TAG = "tv-detail-backdrop"

@Composable
internal fun TvDetailBackdrop(card: Card?, scale: Float, scrollPixels: () -> Float) {
    Box(Modifier.fillMaxSize().background(Palette.background)) {
        Box(Modifier.fillMaxWidth().height(1080.dp * scale)
            .offset { IntOffset(0, -scrollPixels().roundToInt()) }.testTag(TV_DETAIL_BACKDROP_TAG).graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
            }) {
            val landscape = card?.landscape?.takeIf { it.isNotBlank() }
            val poster = card?.poster?.takeIf { it.isNotBlank() }
            // A card's landscape can be a dead link, so fall back to the poster once the landscape's retries run out.
            val primary = landscape ?: poster
            val fallback = if (landscape != null) poster?.takeIf { it != landscape } else null
            val art = remember(card?.identity) { ArtFailure(primary) }
            val attempt = art.retryAfterFailure()
            val drawn = if (fallback != null && art.settled) fallback else primary
            val posterOnly = drawn != null && (landscape == null || (fallback != null && art.settled))
            if (drawn != null && !GoneArtwork.contains(drawn)) {
                if (posterOnly) {
                    Box(Modifier.align(Alignment.CenterEnd)
                        .padding(end = 128.dp * scale, top = 80.dp * scale, bottom = 180.dp * scale)
                        .width(360.dp * scale).aspectRatio(2f / 3f)
                        .clip(RoundedCornerShape(16.dp * scale)).background(Palette.surface)) {
                        key(attempt) {
                            BufferedArtwork(drawn, Modifier.fillMaxSize(),
                                onReady = { art.ready() }, onError = { _, throwable -> art.fail(throwable, drawn) })
                        }
                    }
                } else {
                    key(attempt) {
                        BufferedArtwork(drawn, Modifier.fillMaxSize(),
                            if (card?.identity?.kind == "series") BiasAlignment(.2f, -.6f) else BiasAlignment(0f, -.4f),
                            onReady = { art.ready() }, onError = { _, throwable -> art.fail(throwable, drawn) })
                    }
                    Box(Modifier.fillMaxSize().background(Scrim.tvDetailWide))
                    Box(Modifier.offset(y = 600.dp * scale).fillMaxWidth().height(480.dp * scale).background(Scrim.tvDetailTall))
                }
            }
        }
    }
}
