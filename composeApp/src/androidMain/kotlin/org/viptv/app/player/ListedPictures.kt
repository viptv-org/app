package org.viptv.app.player

import android.net.Uri
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.avi.AviExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader

// Media3 drops a track whose format it doesn't know, so its track list alone makes such a film look like sound only.
@UnstableApi
internal class ListedPictures {
    @Volatile var any = false
        private set

    fun found() { any = true }

    fun noticedBy(extractors: ExtractorsFactory, parsers: SubtitleParser.Factory, matroskaFlags: Int): ExtractorsFactory = object : ExtractorsFactory {
        override fun createExtractors(): Array<Extractor> = extractors.createExtractors().noticing()
        override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
            extractors.createExtractors(uri, responseHeaders).noticing()

        private fun Array<Extractor>.noticing() = map {
            when (it) {
                is LibassMatroskaExtractor -> it
                is MatroskaExtractor -> matroska(parsers, matroskaFlags)
                is TsExtractor -> TsExtractor(TsExtractor.MODE_SINGLE_PMT, 0, parsers, TimestampAdjuster(0), streams(), TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES)
                is Mp4Extractor, is FragmentedMp4Extractor -> WatchedExtractor(it, Boxes()::watched)
                is AviExtractor -> WatchedExtractor(it) { input -> input.also { found() } }
                else -> it
            }
        }.toTypedArray()
    }

    private fun matroska(parsers: SubtitleParser.Factory, flags: Int) = object : MatroskaExtractor(parsers, flags) {
        override fun integerElement(id: Int, value: Long) {
            super.integerElement(id, value)
            if (listsAPicture(id, value)) found()
        }
    }

    private fun streams(known: TsPayloadReader.Factory = DefaultTsPayloadReaderFactory()) = object : TsPayloadReader.Factory by known {
        override fun createPayloadReader(streamType: Int, esInfo: TsPayloadReader.EsInfo): TsPayloadReader? {
            if (streamType in UnknownPictureStreams) found()
            return known.createPayloadReader(streamType, esInfo)
        }
    }

    // An audiobook keeps the pictures of its chapters in a track that is switched off.
    private inner class Boxes {
        private var shown = true

        fun watched(input: ExtractorInput): ExtractorInput = if (any) input else object : ForwardingExtractorInput(input) {
            override fun readFully(target: ByteArray, offset: Int, length: Int) {
                super.readFully(target, offset, length)
                if (target.names("tkhd", at = 4)) shown = target.getOrElse(11) { 1 } % 2 != 0
                if (shown && target.names("hdlr", at = 4) && target.names("vide", at = 16)) found()
            }
        }
    }
}

internal fun listsAPicture(matroskaElement: Int, value: Long) = matroskaElement == MATROSKA_TRACK_TYPE && value == 1L

@UnstableApi
private class WatchedExtractor(private val extractor: Extractor, private val watched: (ExtractorInput) -> ExtractorInput) : Extractor by extractor {
    override fun read(input: ExtractorInput, seekPosition: PositionHolder) = extractor.read(watched(input), seekPosition)
    override fun getSniffFailureDetails() = extractor.sniffFailureDetails
    override fun getUnderlyingImplementation(): Extractor = extractor.underlyingImplementation
}

private fun ByteArray.names(box: String, at: Int) = size >= at + box.length && box.indices.all { this[at + it] == box[it].code.toByte() }

private const val MATROSKA_TRACK_TYPE = 0x83

private val UnknownPictureStreams = mapOf("MPEG-1" to 0x01, "JPEG 2000" to 0x21, "VVC" to 0x33, "AVS" to 0x42, "Dirac" to 0xD1,
    "AVS2" to 0xD2, "AVS3" to 0xD4, "VC-1" to 0xEA).values
