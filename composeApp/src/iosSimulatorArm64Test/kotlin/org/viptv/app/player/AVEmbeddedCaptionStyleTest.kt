@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVTextStyleRule
import platform.AVFoundation.textStyleRules
import platform.CoreFoundation.CFStringRef
import platform.CoreMedia.kCMTextMarkupAttribute_BackgroundColorARGB
import platform.CoreMedia.kCMTextMarkupAttribute_CharacterEdgeStyle
import platform.CoreMedia.kCMTextMarkupAttribute_ForegroundColorARGB
import platform.CoreMedia.kCMTextMarkupAttribute_RelativeFontSize
import platform.CoreMedia.kCMTextMarkupCharacterEdgeStyle_None
import platform.CoreMedia.kCMTextMarkupCharacterEdgeStyle_Uniform
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import kotlin.test.*

class AVEmbeddedCaptionStyleTest {
    private fun attributes(style: EmbeddedCaptionStyle): Map<Any?, *> =
        embeddedCaptionTextStyleRules(style).single().textMarkupAttributes

    private fun attribute(attributes: Map<Any?, *>, name: CFStringRef?): Any? {
        val expected = cfStringText(name)
        return attributes.entries.firstOrNull { (key, _) -> key.toString() == expected }?.value
    }

    private fun number(value: Any?): Double = when (value) {
        is NSNumber -> value.doubleValue
        is Number -> value.toDouble()
        else -> fail("Expected a number, got $value")
    }

    private fun channels(attributes: Map<Any?, *>, name: CFStringRef?): List<Double> {
        val value = attribute(attributes, name) ?: fail("Missing ${cfStringText(name)}")
        val list = value as? List<*> ?: fail("Expected colour channels, got $value")
        return list.map(::number)
    }

    private fun assertChannels(expected: List<Double>, actual: List<Double>) {
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (want, got) -> assertEquals(want, got, 1.0 / 255.0) }
    }

    @Test fun noBackgroundUsesATransparentBackgroundAndAUniformOutline() {
        val attributes = attributes(embeddedCaptionStyle(1f, "#FFFFFF", CAPTION_NO_BOX))
        assertEquals(100.0, number(attribute(attributes, kCMTextMarkupAttribute_RelativeFontSize)), .001)
        assertChannels(listOf(1.0, 1.0, 1.0, 1.0), channels(attributes, kCMTextMarkupAttribute_ForegroundColorARGB))
        assertChannels(listOf(0.0, 0.0, 0.0, 0.0), channels(attributes, kCMTextMarkupAttribute_BackgroundColorARGB))
        assertEquals(cfStringText(kCMTextMarkupCharacterEdgeStyle_Uniform),
            attribute(attributes, kCMTextMarkupAttribute_CharacterEdgeStyle).toString())
        assertNull(embeddedCaptionTextStyleRules(embeddedCaptionStyle(1f, "#FFFFFF", CAPTION_NO_BOX)).single().textSelector)
    }

    @Test fun transparentAndUnreadableBackgroundsFallBackToTheOutline() {
        listOf(null, CAPTION_NO_BOX, "#00FFFFFF", "", "not-a-colour", "#GG000000").forEach { background ->
            assertEquals(EmbeddedCaptionEdge.Outline, embeddedCaptionStyle(1f, null, background).edge, "$background")
            val attributes = attributes(embeddedCaptionStyle(1f, null, background))
            assertChannels(listOf(0.0, 0.0, 0.0, 0.0), channels(attributes, kCMTextMarkupAttribute_BackgroundColorARGB))
            assertEquals(cfStringText(kCMTextMarkupCharacterEdgeStyle_Uniform),
                attribute(attributes, kCMTextMarkupAttribute_CharacterEdgeStyle).toString())
        }
    }

    @Test fun aBoxSetsItsColourAndTurnsTheOutlineOff() {
        val attributes = attributes(embeddedCaptionStyle(1.25f, "#80FFEEAA", "#B3000000"))
        assertEquals(125.0, number(attribute(attributes, kCMTextMarkupAttribute_RelativeFontSize)), .001)
        assertChannels(listOf(0x80 / 255.0, 1.0, 0xEE / 255.0, 0xAA / 255.0),
            channels(attributes, kCMTextMarkupAttribute_ForegroundColorARGB))
        assertChannels(listOf(0xB3 / 255.0, 0.0, 0.0, 0.0), channels(attributes, kCMTextMarkupAttribute_BackgroundColorARGB))
        assertEquals(cfStringText(kCMTextMarkupCharacterEdgeStyle_None),
            attribute(attributes, kCMTextMarkupAttribute_CharacterEdgeStyle).toString())
    }

    @Test fun malformedTextColourKeepsWhiteAndSizeStaysBounded() {
        assertEquals(0xFFFFFFFF.toInt(), embeddedCaptionStyle(99f, "red", CAPTION_NO_BOX).foreground)
        assertEquals(200.0, embeddedCaptionStyle(99f, null, CAPTION_NO_BOX).relativeSizePercent, .001)
        assertEquals(50.0, embeddedCaptionStyle(-1f, null, CAPTION_NO_BOX).relativeSizePercent, .001)
        assertEquals(100.0, embeddedCaptionStyle(Float.NaN, null, CAPTION_NO_BOX).relativeSizePercent, .001)
        listOf(.75f, 1f, 1.25f, 1.5f).forEach { scale ->
            assertEquals(scale * 100.0, embeddedCaptionStyle(scale, null, CAPTION_NO_BOX).relativeSizePercent, .001)
        }
    }

    @Test fun replacingTheStyleReplacesTheItemRules() {
        val item = AVPlayerItem(uRL = NSURL.fileURLWithPath("/nonexistent/caption-fixture.m3u8"))
        item.applyEmbeddedCaptionStyle(embeddedCaptionStyle(1f, "#FFFFFF", CAPTION_NO_BOX))
        val outline = (item.textStyleRules?.single() as AVTextStyleRule).textMarkupAttributes
        assertEquals(cfStringText(kCMTextMarkupCharacterEdgeStyle_Uniform),
            attribute(outline, kCMTextMarkupAttribute_CharacterEdgeStyle).toString())

        item.applyEmbeddedCaptionStyle(embeddedCaptionStyle(1.5f, "#FFEEAA", "#B3000000"))
        val box = (item.textStyleRules?.single() as AVTextStyleRule).textMarkupAttributes
        assertEquals(150.0, number(attribute(box, kCMTextMarkupAttribute_RelativeFontSize)), .001)
        assertChannels(listOf(0xB3 / 255.0, 0.0, 0.0, 0.0), channels(box, kCMTextMarkupAttribute_BackgroundColorARGB))
        assertEquals(cfStringText(kCMTextMarkupCharacterEdgeStyle_None),
            attribute(box, kCMTextMarkupAttribute_CharacterEdgeStyle).toString())
    }
}
