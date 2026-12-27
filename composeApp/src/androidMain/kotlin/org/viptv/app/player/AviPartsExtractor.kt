package org.viptv.app.player

import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.avi.AviExtractor
import org.viptv.app.downloads.AviIndex
import org.viptv.app.downloads.AviStream
import org.viptv.app.downloads.aviId
import org.viptv.app.downloads.aviSize
import org.viptv.app.downloads.aviStreamOf

@UnstableApi
internal class AviPlaces(private val startUs: Long) {
    @Volatile private var index: AviIndex? = null

    fun reaches(timeUs: Long) = index?.reaches(timeUs) != false

    fun over(extractor: Extractor, look: (length: Long, tracks: Set<Int>) -> AviIndex?): Extractor =
        if (extractor.underlyingImplementation is AviExtractor) AviPartsExtractor(extractor, look) else extractor

    private fun seekMap(index: AviIndex): SeekMap = if (!index.reaches(startUs)) SeekMap.Unseekable(index.durationUs) else object : SeekMap {
        override fun isSeekable() = true
        override fun getDurationUs() = index.durationUs
        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            val before = index.before(timeUs).let { SeekPoint(it.timeUs, it.offset) }
            return index.after(timeUs)?.let { SeekMap.SeekPoints(before, SeekPoint(it.timeUs, it.offset)) } ?: SeekMap.SeekPoints(before)
        }
    }

    // Media3 reads the first gigabyte of a long AVI only: every later part is a RIFF list of its own.
    private inner class AviPartsExtractor(private val extractor: Extractor, private val look: (Long, Set<Int>) -> AviIndex?) : Extractor by extractor {
        private val tracks = mutableMapOf<Int, TrackOutput>()
        private var output: ExtractorOutput? = null
        private var listed = false
        private var parts: AviReader? = null

        override fun init(output: ExtractorOutput) {
            this.output = output
            extractor.init(object : ExtractorOutput by output {
                override fun track(id: Int, type: Int) = output.track(id, type).also { tracks[id] = it }
                override fun endTracks() { output.endTracks(); listed = true }
            })
        }

        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
            if (listed) {
                index = if (input.length == C.LENGTH_UNSET.toLong()) null else look(input.length, tracks.keys)
                listed = false
                index?.let {
                    parts = AviReader(it, tracks)
                    output?.seekMap(seekMap(it))
                }
            }
            return parts?.read(input, seekPosition) ?: extractor.read(input, seekPosition)
        }

        override fun seek(position: Long, timeUs: Long) = parts?.seek(position) ?: extractor.seek(position, timeUs)
        override fun getSniffFailureDetails() = extractor.sniffFailureDetails
        override fun getUnderlyingImplementation(): Extractor = extractor.underlyingImplementation
    }
}

@UnstableApi
private class AviReader(private val index: AviIndex, outputs: Map<Int, TrackOutput>) {
    private val tracks = index.streams.associate { it.id to AviTrack(it, outputs.getValue(it.id)) }
    private val header = ByteArray(LIST_HEADER_BYTES)
    private var reading: AviTrack? = null

    fun seek(position: Long) {
        reading = null
        tracks.values.forEach { it.seek(position) }
    }

    fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        reading?.let { if (it.read(input)) reading = null; return Extractor.RESULT_CONTINUE }
        val at = input.position + (input.position and 1)
        val left = input.length - at
        if (left < CHUNK_HEADER_BYTES) return Extractor.RESULT_END_OF_INPUT
        input.skipFully((at - input.position).toInt())
        input.resetPeekPosition()
        header.fill(0)
        input.peekFully(header, 0, minOf(left, LIST_HEADER_BYTES.toLong()).toInt())
        val id = header.aviId(0)
        val size = header.aviSize(4)
        val holds = if (id == "RIFF" || id == "LIST") header.aviId(8) else null
        if (holds in OPENED) return input.past(LIST_HEADER_BYTES)
        val track = tracks[aviStreamOf(id)]
        if (header.take(4).any { it !in PRINTABLE } || id == "RIFF" || track != null && size > LARGEST_SAMPLE_BYTES) {
            if (at < index.lastOffset) throw ParserException.createForMalformedContainer("AVI chunk", null)
            return Extractor.RESULT_END_OF_INPUT
        }
        if (at + CHUNK_HEADER_BYTES + size > input.length) return Extractor.RESULT_END_OF_INPUT
        if (track != null) {
            input.skipFully(CHUNK_HEADER_BYTES)
            if (!track.begin(size.toInt())) reading = track
            return Extractor.RESULT_CONTINUE
        }
        val next = at + CHUNK_HEADER_BYTES + size + (size and 1)
        if (next - at <= READ_PAST_BYTES) return input.past((minOf(next, input.length) - at).toInt())
        if (next >= input.length) return Extractor.RESULT_END_OF_INPUT
        seekPosition.position = next
        return Extractor.RESULT_SEEK
    }

    private fun ExtractorInput.past(bytes: Int): Int { skipFully(bytes); return Extractor.RESULT_CONTINUE }
}

@UnstableApi
private class AviTrack(private val stream: AviStream, private val output: TrackOutput) {
    private var chunk = 0
    private var bytesBefore = 0L
    private var size = 0
    private var left = 0

    fun seek(position: Long) {
        chunk = stream.chunkFrom(position)
        bytesBefore = stream.bytesBefore(chunk)
    }

    fun begin(size: Int): Boolean {
        this.size = size
        left = size
        return size == 0 && ends()
    }

    fun read(input: ExtractorInput): Boolean {
        left -= output.sampleData(input, left, false)
        return left == 0 && ends()
    }

    private fun ends(): Boolean {
        if (size > 0) output.sampleMetadata(stream.timeUs(chunk, bytesBefore), if (stream.keyframe(chunk)) C.BUFFER_FLAG_KEY_FRAME else 0, size, 0, null)
        chunk++
        bytesBefore += size
        return true
    }
}

private val OPENED = setOf("AVI ", "AVIX", "movi", "rec ")
private val PRINTABLE = 0x20..0x7E
private const val CHUNK_HEADER_BYTES = 8
private const val LIST_HEADER_BYTES = 12
private const val READ_PAST_BYTES = 256 * 1024
private const val LARGEST_SAMPLE_BYTES = 64L shl 20
