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
import org.viptv.app.components.PictureFrame
import org.viptv.app.components.rememberPictureChoice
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
            val choice = rememberPictureChoice(card, PictureFrame.Backdrop)
            choice.art?.let { art ->
                if (art.poster) {
                    Box(Modifier.align(Alignment.CenterEnd)
                        .padding(end = 128.dp * scale, top = 80.dp * scale, bottom = 180.dp * scale)
                        .width(360.dp * scale).aspectRatio(2f / 3f)
                        .clip(RoundedCornerShape(16.dp * scale)).background(Palette.surface)) {
                        key(choice.attempt) {
                            BufferedArtwork(art.url, Modifier.fillMaxSize(), onReady = { choice.ready() }, onError = choice::fail)
                        }
                    }
                } else {
                    key(choice.attempt) {
                        BufferedArtwork(art.url, Modifier.fillMaxSize(),
                            if (card?.identity?.kind == "series") BiasAlignment(.2f, -.6f) else BiasAlignment(0f, -.4f),
                            onReady = { choice.ready() }, onError = choice::fail)
                    }
                    Box(Modifier.fillMaxSize().background(Scrim.tvDetailWide))
                    Box(Modifier.offset(y = 600.dp * scale).fillMaxWidth().height(480.dp * scale).background(Scrim.tvDetailTall))
                }
            }
        }
    }
}
