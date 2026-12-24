package org.viptv.app.connection

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import org.viptv.app.features.settings.qualityLabel
import platform.UIKit.UIScreen
import kotlin.test.*

@OptIn(ExperimentalForeignApi::class)
class IosDisplayHeightTest {
    private val nativeShortSide = UIScreen.mainScreen.nativeBounds.useContents { minOf(size.width, size.height).toInt() }

    @Test fun theDisplayShortSideIsTheNativeBoundsShortSide() {
        assertTrue(nativeShortSide > 0)
        assertEquals(nativeShortSide, platformDisplayShortSide())
    }

    @Test fun autoQualityNamesTheSnappedDisplayHeight() {
        val height = assertNotNull(deviceMaxVideoHeight())
        assertEquals(snapVideoHeight(nativeShortSide), height)
        assertEquals(autoQualityLabel(height), qualityLabel(null, height))
        assertEquals("Auto", autoQualityLabel(null))
    }
}
