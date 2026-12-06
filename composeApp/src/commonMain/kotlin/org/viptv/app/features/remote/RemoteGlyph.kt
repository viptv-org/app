package org.viptv.app.features.remote

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

internal val RemoteGlyph: ImageVector by lazy {
    ImageVector.Builder("Remote", 24.dp, 24.dp, 24f, 24f).addPath(
        addPathNodes("M10 2h4a3 3 0 0 1 3 3v14a3 3 0 0 1 -3 3h-4a3 3 0 0 1 -3 -3V5a3 3 0 0 1 3 -3z M14 8a2 2 0 1 0 -4 0a2 2 0 1 0 4 0 M12 14h.01 M12 17h.01"),
        stroke = SolidColor(Color.White), strokeLineWidth = 2.1f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ).build()
}
