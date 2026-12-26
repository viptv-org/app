package org.viptv.app.player

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.mkv.MatroskaExtractor
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.runBlocking
import org.viptv.app.downloads.ByteRanges
import org.viptv.app.downloads.ClusterSeeker
import org.viptv.app.downloads.ReadLimit
import org.viptv.app.downloads.matroskaSeeking

@UnstableApi
internal class StreamSeeking(private val base: DataSource.Factory, private val report: (String) -> Unit) {
    @Volatile private var places: StreamPlaces? = null

    val sources = DataSource.Factory { PlacedDataSource(base.createDataSource()) { places } }

    fun extractors(plain: ExtractorsFactory): ExtractorsFactory = object : ExtractorsFactory {
        override fun createExtractors(): Array<Extractor> = plain.createExtractors()
        override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
            plain.createExtractors(uri, responseHeaders).map {
                if (it.underlyingImplementation is MatroskaExtractor) SeekMapExtractor(it) { found, length -> seekMap(found, uri, length) } else it
            }.toTypedArray()
    }

    private fun seekMap(found: SeekMap, uri: Uri, length: Long): SeekMap {
        if (found.isSeekable || length == C.LENGTH_UNSET.toLong()) return found
        val seeking = try { looking("check", uri, length) { matroskaSeeking(it, length) } } catch (_: IOException) { null }
        report("stream_seeking=${seeking?.reason ?: "Unreadable"}")
        val clusters = seeking?.clusters ?: return found
        return StreamPlaces(clusters, found.durationUs) { timeUs -> looking("place", uri, length) { clusters.before(it, timeUs) }.offset }.also { places = it }
    }

    private fun <T> looking(what: String, uri: Uri, length: Long, look: suspend (ByteRanges) -> T): T {
        val started = SystemClock.elapsedRealtime()
        val blocks = StreamBlocks(base.createDataSource(), uri, length)
        return try { runBlocking { look(blocks) } } catch (_: InterruptedException) { throw InterruptedIOException() }
            finally { report("stream_${what}_ms=${SystemClock.elapsedRealtime() - started} stream_${what}_blocks=${blocks.loaded}") }
    }
}

// Only the loading thread may wait for the network, so a place is a marked position that is looked up when the stream opens there.
@UnstableApi
private class StreamPlaces(private val clusters: ClusterSeeker, private val listedDurationUs: Long, private val look: (Long) -> Long) : SeekMap {
    @Volatile private var found: Pair<Long, Long>? = null

    override fun isSeekable() = true
    override fun getDurationUs() = clusters.durationUs ?: listedDurationUs
    override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint(timeUs, (timeUs / PLACE_STEP_US + 1) shl PLACE_SHIFT))

    fun position(marked: Long): Long {
        val place = marked ushr PLACE_SHIFT
        if (place == 0L) return marked
        val offset = found?.takeIf { it.first == place }?.second ?: look((place - 1) * PLACE_STEP_US).also { found = place to it }
        return offset + (marked and (1L shl PLACE_SHIFT) - 1)
    }
}

@UnstableApi
private class PlacedDataSource(private val source: DataSource, private val places: () -> StreamPlaces?) : DataSource by source {
    override fun open(dataSpec: DataSpec): Long = source.open(places()?.let { dataSpec.buildUpon().setPosition(it.position(dataSpec.position)).build() } ?: dataSpec)
    override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders
}

@UnstableApi
internal class StreamBlocks(private val source: DataSource, private var uri: Uri, private val length: Long, private val limit: Int = LOOKUP_BLOCKS) : ByteRanges {
    private val blocks = object : LinkedHashMap<Long, ByteArray>(KEPT_BLOCKS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>) = size > KEPT_BLOCKS
    }
    var loaded = 0
        private set

    override suspend fun read(offset: Long, count: Int): ByteArray {
        val bytes = ByteArray(minOf(count.toLong(), length - offset).coerceAtLeast(0).toInt())
        var done = 0
        while (done < bytes.size) {
            val at = offset + done
            val block = blocks.getOrPut(at / BLOCK_BYTES) { load(at / BLOCK_BYTES * BLOCK_BYTES) }
            val from = (at % BLOCK_BYTES).toInt()
            val size = minOf(bytes.size - done, block.size - from)
            block.copyInto(bytes, done, from, from + size)
            done += size
        }
        return bytes
    }

    private fun load(start: Long): ByteArray {
        if (loaded == limit) throw ReadLimit()
        loaded++
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val bytes = ByteArray(minOf(BLOCK_BYTES.toLong(), length - start).toInt())
        try {
            source.open(DataSpec(uri, start, bytes.size.toLong()))
            if (source.responseHeaders.keys.none { it.equals("Content-Range", ignoreCase = true) }) throw IOException("no byte ranges")
            uri = source.uri ?: uri
            var at = 0
            while (at < bytes.size) {
                val read = source.read(bytes, at, bytes.size - at)
                if (read == C.RESULT_END_OF_INPUT) throw EOFException()
                at += read
            }
        } finally { source.close() }
        return bytes
    }
}

private const val BLOCK_BYTES = 1 shl 20
private const val KEPT_BLOCKS = 8
private const val LOOKUP_BLOCKS = 64
private const val PLACE_SHIFT = 40
private const val PLACE_STEP_US = 100_000L
