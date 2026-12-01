package org.viptv.app.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import java.util.concurrent.atomic.AtomicInteger

@UnstableApi
internal class Media3CleanedSubtitleParsers(private val delegate: SubtitleParser.Factory = DefaultSubtitleParserFactory()) : SubtitleParser.Factory {
    val dropped = AtomicInteger()

    override fun supportsFormat(format: Format) = delegate.supportsFormat(format)
    override fun getCueReplacementBehavior(format: Format) = delegate.getCueReplacementBehavior(format)
    override fun create(format: Format): SubtitleParser {
        val parser = delegate.create(format)
        if (format.sampleMimeType != MimeTypes.TEXT_SSA) return parser
        val initialization = format.initializationData
        val visibility = AssVisibility(initialization.getOrNull(1)?.decodeToString().orEmpty(), initialization.getOrNull(0)?.decodeToString())
        return CleanedAssParser(parser, visibility, dropped)
    }
}

@UnstableApi
private class CleanedAssParser(private val delegate: SubtitleParser, private val visibility: AssVisibility,
    private val dropped: AtomicInteger) : SubtitleParser {
    override fun parse(data: ByteArray, offset: Int, length: Int, outputOptions: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>) {
        val cleaned = visibility.clean(data.decodeToString(offset, offset + length))
        if (cleaned.dropped == 0) return delegate.parse(data, offset, length, outputOptions, output)
        dropped.addAndGet(cleaned.dropped)
        val bytes = cleaned.text.encodeToByteArray()
        delegate.parse(bytes, 0, bytes.size, outputOptions, output)
    }

    override fun getCueReplacementBehavior() = delegate.cueReplacementBehavior
    override fun reset() = delegate.reset()
}
