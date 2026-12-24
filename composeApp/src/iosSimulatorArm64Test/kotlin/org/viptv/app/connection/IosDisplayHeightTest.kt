package org.viptv.app.connection

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import org.viptv.app.features.settings.qualityLabel
import platform.UIKit.UIScreen
import kotlin.test.*

@OptIn(ExperimentalForeignApi::class)
class IosDisplayHeightTest {
    private val nativeBounds = UIScreen.mainScreen.nativeBounds.useContents { size.width.toInt() to size.height.toInt() }

    @Test fun theShortSideIsTheSmallerNativeDimension() {
        assertEquals(1179, displayShortSide(1179, 2556))
        assertEquals(1179, displayShortSide(2556, 1179))
        assertEquals(1668, displayShortSide(1668, 2388))
        assertNull(displayShortSide(0, 0))
        assertNull(displayShortSide(0, 2556))
    }

    @Test fun theLiveReadMatchesTheNativeScreenBounds() {
        assertEquals(displayShortSide(nativeBounds.first, nativeBounds.second), platformDisplayShortSide())
    }

    @Test fun theDeviceHeightFollowsTheLiveRead() {
        assertEquals(platformDisplayShortSide()?.let(::snapVideoHeight), deviceMaxVideoHeight())
    }

    @Test fun autoQualityNamesTheSnappedDisplayHeight() {
        val phone = assertNotNull(displayShortSide(1179, 2556)).let(::snapVideoHeight)
        assertEquals(1080, phone)
        assertEquals("Auto (this device: 1080p)", autoQualityLabel(phone))
        assertEquals(autoQualityLabel(phone), qualityLabel(null, phone))
        val tablet = assertNotNull(displayShortSide(1668, 2388)).let(::snapVideoHeight)
        assertEquals("Auto (this device: 1440p)", autoQualityLabel(tablet))
        assertEquals("Auto", autoQualityLabel(null))
    }
}
