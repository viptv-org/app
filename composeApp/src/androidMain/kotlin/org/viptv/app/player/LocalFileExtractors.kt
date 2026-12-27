package org.viptv.app.player

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackAwareSeekMap
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.Mp4Extractor
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.viptv.app.downloads.ByteRanges
import org.viptv.app.downloads.ClusterSeeker
import org.viptv.app.downloads.SeekPlace
import org.viptv.app.downloads.aviIndex
import org.viptv.app.downloads.matroskaSeeking
import org.viptv.app.downloads.range

@UnstableApi
internal class LocalFile(val places: LocalFilePlaces?, val end: LocalFileEnd)

@UnstableApi
internal fun localFileExtractors(report: (String) -> Unit, opened: (LocalFile) -> Unit, avi: AviPlaces,
    extractors: (matroskaFlags: Int) -> ExtractorsFactory): ExtractorsFactory {
    val plain = extractors(0)
    val withoutCues = extractors(MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES)
    return object : ExtractorsFactory {
        override fun createExtractors(): Array<Extractor> = plain.createExtractors()

        override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
            val file = uri.path?.takeIf { uri.scheme == "file" }?.let(::File) ?: return plain.createExtractors(uri, responseHeaders)
            val started = SystemClock.elapsedRealtime()
            val seeking = try { file.ranges { matroskaSeeking(it, file.length()) } } catch (_: IOException) { null }
            report("local_file_seeking=${seeking?.reason ?: "NotMatroska"} local_file_check_ms=${SystemClock.elapsedRealtime() - started}")
            val places = seeking?.clusters?.let { clusters ->
                LocalFilePlaces(file, try { file.ranges { clusters.reachingTheLastBlock(it, LAST_BLOCK_BYTES) } } catch (_: IOException) { clusters })
            }
            val end = LocalFileEnd(file, seeking)
            opened(LocalFile(places, end))
            return (if (places != null) withoutCues else plain).createExtractors(uri, responseHeaders)
                .map { if (places != null && it.underlyingImplementation is MatroskaExtractor) SeekMapExtractor(it) { _, _ -> places } else it.reachingTheLastIndexEntry() }
                .map { avi.over(it) { length, tracks -> file.ranges { ranges -> aviIndex(ranges, length, tracks) } } }
                .map { PartialFileExtractor(it, end) }.toTypedArray()
        }
    }
}

internal fun <T> File.ranges(read: suspend (ByteRanges) -> T): T = RandomAccessFile(this, "r").use { file ->
    runBlocking { read { offset, count -> file.range(offset, count) } }
}

private const val LAST_BLOCK_BYTES = 24L shl 20
internal const val FARTHEST_BEFORE_US = 120_000_000L

@UnstableApi
internal class SeekMapExtractor(private val extractor: Extractor, private val replace: (found: SeekMap, length: Long) -> SeekMap) : Extractor by extractor {
    private var length = C.LENGTH_UNSET.toLong()
    override fun init(output: ExtractorOutput) = extractor.init(object : ExtractorOutput by output {
        override fun seekMap(seekMap: SeekMap) = output.seekMap(replace(seekMap, length))
    })
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        length = input.length
        return extractor.read(input, seekPosition)
    }
    override fun getSniffFailureDetails() = extractor.sniffFailureDetails
    override fun getUnderlyingImplementation(): Extractor = extractor.underlyingImplementation
}

@UnstableApi
internal fun Extractor.reachingTheLastIndexEntry(): Extractor =
    if (underlyingImplementation is MatroskaExtractor || underlyingImplementation is Mp4Extractor) SeekMapExtractor(this) { found, _ -> found.reachingTheLastIndexEntry() } else this

@UnstableApi
internal fun SeekMap.reachingTheLastIndexEntry(): SeekMap {
    val listedUs = durationUs
    if (!isSeekable || listedUs == C.TIME_UNSET) return this
    val lastUs = lastEntryUs() ?: return this
    return if (lastUs <= listedUs + INDEX_PAST_MILLIS * 1_000) this else WholeIndex(this, lastUs)
}

// Media3 answers with the asked time itself where it finds no index, as for an MP4 without a picture track.
@UnstableApi
private fun SeekMap.lastEntryUs(): Long? = entriesAt(Long.MAX_VALUE).foundUs()
    ?: (this as? TrackAwareSeekMap)?.getSeekPoints(Long.MAX_VALUE, 0)?.foundUs()

@UnstableApi
private fun SeekMap.SeekPoints.foundUs(): Long? = second.timeUs.takeIf { it != Long.MAX_VALUE }

@UnstableApi
private class WholeIndex(private val found: SeekMap, private val lastUs: Long) : SeekMap by found {
    override fun getDurationUs() = lastUs
    override fun getSeekPoints(timeUs: Long) = found.entriesAt(timeUs)
}

// Media3 leaves Matroska entries past the header's length out of the plain lookup, but not out of the one by track.
@UnstableApi
private fun SeekMap.entriesAt(timeUs: Long): SeekMap.SeekPoints =
    if (this is TrackAwareSeekMap) getSeekPoints(timeUs, C.INDEX_UNSET) else getSeekPoints(timeUs)

@UnstableApi
internal class LocalFilePlaces(private val file: File, private val clusters: ClusterSeeker) : SeekMap {
    @Volatile private var found: Pair<Long, SeekPlace>? = null
    @Volatile private var closed = false

    override fun isSeekable() = true
    override fun getDurationUs() = clusters.durationUs ?: C.TIME_UNSET
    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        val place = try { known(timeUs) ?: file.ranges { clusters.before(it.whileOpen(), timeUs) }.also { found = timeUs to it } }
            catch (_: IOException) { found?.second?.takeIf { it.timeUs <= timeUs } ?: return SeekMap.SeekPoints(SeekPoint.START) }
        return SeekMap.SeekPoints(SeekPoint(place.timeUs, place.offset))
    }

    suspend fun reaches(timeUs: Long): Boolean {
        val place = known(timeUs) ?: look { clusters.before(it, timeUs) }
        found = timeUs to place
        return timeUs - place.timeUs <= FARTHEST_BEFORE_US || look { clusters.after(it, place.offset + 1) }.let { it == null || it.timeUs > timeUs }
    }

    private suspend fun <T> look(find: suspend (ByteRanges) -> T): T = withContext(Dispatchers.IO) {
        RandomAccessFile(file, "r").use { source ->
            find { offset, count -> currentCoroutineContext().ensureActive(); source.range(offset, count) }
        }
    }

    fun close() { closed = true }

    private fun known(timeUs: Long) = found?.takeIf { it.first == timeUs }?.second

    private fun ByteRanges.whileOpen() = ByteRanges { offset, count -> if (closed) throw IOException("closed") else read(offset, count) }
}
