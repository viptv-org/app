package org.viptv.app.player

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVTextStyleRule
import platform.AVFoundation.textStyleRules
import platform.CoreFoundation.CFStringGetCString
import platform.CoreFoundation.CFStringGetLength
import platform.CoreFoundation.CFStringGetMaximumSizeForEncoding
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreMedia.kCMTextMarkupAttribute_BackgroundColorARGB
import platform.CoreMedia.kCMTextMarkupAttribute_CharacterEdgeStyle
import platform.CoreMedia.kCMTextMarkupAttribute_ForegroundColorARGB
import platform.CoreMedia.kCMTextMarkupAttribute_RelativeFontSize
import platform.CoreMedia.kCMTextMarkupCharacterEdgeStyle_None
import platform.CoreMedia.kCMTextMarkupCharacterEdgeStyle_Uniform

internal data class EmbeddedCaptionStyle(
    val relativeSizePercent: Double,
    val foreground: Int,
    val background: Int,
    val edge: EmbeddedCaptionEdge,
)

internal enum class EmbeddedCaptionEdge { Box, Outline }

internal fun embeddedCaptionStyle(scale: Float, textColor: String?, background: String?): EmbeddedCaptionStyle {
    val size = scale.takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f
    val foreground = captionTextArgb(textColor)
    val backing = captionBacking(background)
    return when (backing) {
        is CaptionBacking.Box -> EmbeddedCaptionStyle(size * 100.0, foreground, backing.argb, EmbeddedCaptionEdge.Box)
        CaptionBacking.Outline -> EmbeddedCaptionStyle(size * 100.0, foreground, 0, EmbeddedCaptionEdge.Outline)
    }
}

@OptIn(ExperimentalForeignApi::class)
internal fun cfStringText(value: CFStringRef?): String = memScoped {
    val capacity = CFStringGetMaximumSizeForEncoding(CFStringGetLength(value), kCFStringEncodingUTF8) + 1
    val buffer = allocArray<ByteVar>(capacity.toInt())
    CFStringGetCString(value, buffer, capacity, kCFStringEncodingUTF8)
    buffer.toKString()
}

@OptIn(ExperimentalForeignApi::class)
internal fun embeddedCaptionTextStyleRules(style: EmbeddedCaptionStyle): List<AVTextStyleRule> {
    val attributes: Map<Any?, Any?> = mapOf(
        cfStringText(kCMTextMarkupAttribute_RelativeFontSize) to style.relativeSizePercent,
        cfStringText(kCMTextMarkupAttribute_ForegroundColorARGB) to argbChannels(style.foreground),
        cfStringText(kCMTextMarkupAttribute_BackgroundColorARGB) to argbChannels(style.background),
        cfStringText(kCMTextMarkupAttribute_CharacterEdgeStyle) to cfStringText(
            if (style.edge == EmbeddedCaptionEdge.Box) kCMTextMarkupCharacterEdgeStyle_None
            else kCMTextMarkupCharacterEdgeStyle_Uniform
        ),
    )
    return listOf(AVTextStyleRule(attributes))
}

@OptIn(ExperimentalForeignApi::class)
internal fun AVPlayerItem.applyEmbeddedCaptionStyle(style: EmbeddedCaptionStyle) {
    textStyleRules = embeddedCaptionTextStyleRules(style)
}

private fun argbChannels(argb: Int): List<Double> = listOf(
    (argb ushr 24 and 0xFF) / 255.0,
    (argb shr 16 and 0xFF) / 255.0,
    (argb shr 8 and 0xFF) / 255.0,
    (argb and 0xFF) / 255.0,
)
