package org.viptv.app.player

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.mkv.MatroskaExtractor
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.viptv.app.downloads.ByteRanges
import org.viptv.app.downloads.ClusterSeeker
import org.viptv.app.downloads.matroskaSeeking
import org.viptv.app.downloads.range

@UnstableApi
internal fun localFileExtractors(report: (String) -> Unit, extractors: (matroskaFlags: Int) -> ExtractorsFactory): ExtractorsFactory {
    val plain = extractors(0)
    val withoutCues = extractors(MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES)
    return object : ExtractorsFactory {
        override fun createExtractors(): Array<Extractor> = plain.createExtractors()

        override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
            val file = uri.path?.takeIf { uri.scheme == "file" }?.let(::File) ?: return plain.createExtractors(uri, responseHeaders)
            val started = SystemClock.elapsedRealtime()
            val seeking = try { file.ranges { matroskaSeeking(it, file.length()) } } catch (_: IOException) { null }
            report("local_file_seeking=${seeking?.reason ?: "NotMatroska"} local_file_check_ms=${SystemClock.elapsedRealtime() - started}")
            val clusters = seeking?.clusters ?: return plain.createExtractors(uri, responseHeaders)
            return withoutCues.createExtractors(uri, responseHeaders)
                .map { if (it.underlyingImplementation is MatroskaExtractor) ClusterSeekingExtractor(it, ClusterSeekMap(file, clusters)) else it }.toTypedArray()
        }
    }
}

private fun <T> File.ranges(read: suspend (ByteRanges) -> T): T = RandomAccessFile(this, "r").use { file ->
    runBlocking { read { offset, count -> file.range(offset, count) } }
}

@UnstableApi
private class ClusterSeekingExtractor(private val extractor: Extractor, private val clusters: SeekMap) : Extractor by extractor {
    override fun init(output: ExtractorOutput) = extractor.init(object : ExtractorOutput by output {
        override fun seekMap(seekMap: SeekMap) = output.seekMap(clusters)
    })
    override fun getSniffFailureDetails() = extractor.sniffFailureDetails
    override fun getUnderlyingImplementation(): Extractor = extractor.underlyingImplementation
}

@UnstableApi
private class ClusterSeekMap(private val file: File, private val clusters: ClusterSeeker) : SeekMap {
    private var found: Pair<Long, SeekMap.SeekPoints>? = null

    override fun isSeekable() = true
    override fun getDurationUs() = clusters.durationUs
    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        found?.let { (time, points) -> if (time == timeUs) return points }
        val place = try { file.ranges { clusters.before(it, timeUs) } } catch (_: IOException) { return SeekMap.SeekPoints(SeekPoint.START) }
        return SeekMap.SeekPoints(SeekPoint(place.timeUs, place.offset)).also { found = timeUs to it }
    }
}
