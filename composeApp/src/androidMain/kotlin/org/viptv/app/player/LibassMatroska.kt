package org.viptv.app.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.extractor.AssMatroskaExtractor
import java.io.IOException

internal interface LibassEvents {
    val failed: Boolean
    fun fail(error: Throwable)
    fun track(format: Format)
    fun event(trackId: String, startMs: Long, durationMs: Long, data: ByteArray, offset: Int, length: Int)
}

@UnstableApi
internal fun libassExtractors(base: ExtractorsFactory, parsers: SubtitleParser.Factory, handler: AssHandler, events: LibassEvents, matroskaFlags: Int = 0,
    picture: () -> Unit = {}) =
    ExtractorsFactory { base.createExtractors().map { if (it is MatroskaExtractor) LibassMatroskaExtractor(parsers, handler, events, matroskaFlags, picture) else it }.toTypedArray() }

@UnstableApi
internal class LibassMatroskaExtractor(parsers: SubtitleParser.Factory, private val handler: AssHandler, private val events: LibassEvents, flags: Int = 0,
    private val picture: () -> Unit = {}) : AssMatroskaExtractor(parsers, handler, flags) {

    override fun startMasterElement(id: Int, contentPosition: Long, contentSize: Long) {
        val before = OutputField.get(this) as ExtractorOutput?
        super.startMasterElement(id, contentPosition, contentSize)
        if (before != null && OutputField.get(this) !== before)
            OutputField.set(this, before as? LibassExtractorOutput ?: LibassExtractorOutput(before, events) { SampleField.get(this) as ParsableByteArray })
    }

    override fun integerElement(id: Int, value: Long) {
        super.integerElement(id, value)
        if (listsAPicture(id, value)) picture()
    }

    override fun binaryElement(id: Int, contentSize: Int, input: ExtractorInput) {
        if (id != ID_FILE_DATA) return super.binaryElement(id, contentSize, input)
        val start = input.position
        try { super.binaryElement(id, contentSize, input) }
        catch (error: IOException) { throw error }
        catch (error: Throwable) {
            events.fail(error)
            val read = (input.position - start).toInt()
            if (read < contentSize) input.skipFully(contentSize - read)
        }
    }

    private companion object {
        val OutputField = MatroskaExtractor::class.java.getDeclaredField("extractorOutput").apply { isAccessible = true }
        val SampleField = MatroskaExtractor::class.java.getDeclaredField("subtitleSample").apply { isAccessible = true }
    }
}

@UnstableApi
internal class LibassExtractorOutput(private val delegate: ExtractorOutput, private val events: LibassEvents,
    private val sample: () -> ParsableByteArray) : ExtractorOutput {
    override fun track(id: Int, type: Int): TrackOutput = delegate.track(id, type).let { if (type == C.TRACK_TYPE_TEXT) LibassTrackOutput(it, events, sample) else it }
    override fun endTracks() = delegate.endTracks()
    override fun seekMap(seekMap: SeekMap) = delegate.seekMap(seekMap)
}

@UnstableApi
internal class LibassTrackOutput(private val delegate: TrackOutput, private val events: LibassEvents,
    private val sample: () -> ParsableByteArray) : TrackOutput {
    private var trackId: String? = null

    override fun format(format: Format) {
        val ass = format.sampleMimeType == MimeTypes.TEXT_SSA || format.codecs == MimeTypes.TEXT_SSA
        trackId = format.id?.takeIf { ass }
        if (ass && !events.failed) guard { events.track(format) }
        delegate.format(format)
    }

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int) =
        delegate.sampleData(input, length, allowEndOfInput, sampleDataPart)

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = delegate.sampleData(data, length, sampleDataPart)

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        val id = trackId
        if (id != null && timeUs != C.TIME_UNSET && !events.failed) guard {
            val sample = sample()
            val data = sample.data
            val duration = commaEnd(data, sample.limit(), 1)
            val text = commaEnd(data, sample.limit(), 2)
            if (duration > 0 && text > duration) {
                val durationUs = ssaTimecodeUs(data.decodeToString(duration, text - 1))
                if (durationUs != null) events.event(id, timeUs / 1000, durationUs / 1000, data, text, sample.limit() - text)
            }
        }
        delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData)
    }

    private inline fun guard(block: () -> Unit) {
        try { block() } catch (error: Throwable) { events.fail(error) }
    }

    private companion object {
        fun commaEnd(data: ByteArray, limit: Int, count: Int): Int {
            var seen = 0
            for (index in 0 until limit) if (data[index] == ','.code.toByte() && ++seen == count) return index + 1
            return -1
        }

        val Timecode = Regex("""(?:(\d+):)?(\d+):(\d+)[:.](\d+)""")

        fun ssaTimecodeUs(value: String): Long? {
            val match = Timecode.matchEntire(value.trim()) ?: return null
            val (hours, minutes, seconds, fraction) = match.destructured
            return ((hours.toLongOrNull() ?: 0) * 3600 + minutes.toLong() * 60 + seconds.toLong()) * 1_000_000 +
                fraction.toLong() * 1_000_000 / pow10(fraction.length)
        }

        fun pow10(digits: Int): Long = (1..digits).fold(1L) { value, _ -> value * 10 }
    }
}

@UnstableApi
internal class LibassParsers(private val libass: SubtitleParser.Factory, private val cleaned: SubtitleParser.Factory,
    private val events: LibassEvents) : SubtitleParser.Factory {
    override fun supportsFormat(format: Format) = libass.supportsFormat(format) || cleaned.supportsFormat(format)
    override fun getCueReplacementBehavior(format: Format) =
        if (format.sampleMimeType == MimeTypes.TEXT_SSA) cleaned.getCueReplacementBehavior(format) else libass.getCueReplacementBehavior(format)

    override fun create(format: Format): SubtitleParser {
        if (format.sampleMimeType != MimeTypes.TEXT_SSA) return libass.create(format)
        val fallback = cleaned.create(format)
        if (events.failed) return fallback
        val parser = try { libass.create(format) } catch (error: Throwable) { events.fail(error); return fallback }
        return FallbackParser(parser, fallback, events)
    }
}

@UnstableApi
private class FallbackParser(private val libass: SubtitleParser, private val cleaned: SubtitleParser, private val events: LibassEvents) : SubtitleParser {
    override fun parse(data: ByteArray, offset: Int, length: Int, outputOptions: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>) {
        if (!events.failed) {
            try { return libass.parse(data, offset, length, outputOptions, output) } catch (error: Throwable) { events.fail(error) }
        }
        cleaned.parse(data, offset, length, outputOptions, output)
    }

    override fun getCueReplacementBehavior() = cleaned.cueReplacementBehavior
    override fun reset() { runCatching { libass.reset() }; cleaned.reset() }
}
