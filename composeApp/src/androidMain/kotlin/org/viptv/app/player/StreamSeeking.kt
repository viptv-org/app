package org.viptv.app.player

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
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
import org.viptv.app.downloads.FileEnd
import org.viptv.app.downloads.ReadLimit
import org.viptv.app.downloads.aviIndex
import org.viptv.app.downloads.declaredFileEnd
import org.viptv.app.downloads.matroskaSeeking

@UnstableApi
internal class StreamSeeking(private val base: DataSource.Factory, private val startUs: Long, private val readsTheEnd: Boolean, private val avi: AviPlaces, private val report: (String) -> Unit) {
    @Volatile private var places: StreamPlaces? = null
    @Volatile var end: SourceEnd? = null
        private set

    val looksUpPlaces get() = places != null
    val sources = DataSource.Factory { PlacedDataSource(base.createDataSource()) { places } }

    fun extractors(plain: ExtractorsFactory): ExtractorsFactory = object : ExtractorsFactory {
        override fun createExtractors(): Array<Extractor> = plain.createExtractors()
        override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
            val end = StreamEnd({ length -> StreamBlocks(base.createDataSource(), uri, length) }, report).also { this@StreamSeeking.end = it }
            return plain.createExtractors(uri, responseHeaders).map {
                if (it.underlyingImplementation is MatroskaExtractor) SeekMapExtractor(it) { found, length -> seekMap(found, uri, length) } else it.reachingTheLastIndexEntry()
            }.map { avi.over(it) { length, tracks -> StreamBlocks(base.createDataSource(), uri, length).look("index", report) { blocks -> aviIndex(blocks, length, tracks) } } }
                .map { SourceEndExtractor(it, end) }.toTypedArray()
        }
    }

    private fun seekMap(found: SeekMap, uri: Uri, length: Long): SeekMap {
        if (found.isSeekable) return found.reachingTheLastIndexEntry()
        if (length == C.LENGTH_UNSET.toLong()) return found
        places?.let { return it }
        val blocks = StreamBlocks(base.createDataSource(), uri, length)
        val seeking = try { blocks.look("check", report) { matroskaSeeking(it, length) } } catch (_: IOException) { null }
        report("stream_seeking=${seeking?.reason ?: "Unreadable"}")
        val listed = seeking?.clusters ?: return found
        val clusters = if (!readsTheEnd) listed
            else try { blocks.look("end", report) { listed.reachingTheLastBlock(it, LAST_BLOCK_BYTES) } } catch (_: IOException) { listed }
        val candidates = StreamPlaces(clusters, found.durationUs, report) { StreamBlocks(base.createDataSource(), uri, length) }
        try { candidates.find(startUs / PLACE_STEP_US, blocks) } catch (_: IOException) { return found }
        return candidates.also { places = it }
    }
}

@UnstableApi
private class StreamEnd(private val blocks: (length: Long) -> StreamBlocks, private val report: (String) -> Unit) : SourceEnd() {
    override var length = C.LENGTH_UNSET.toLong()
        private set

    // A later part of the stream may be opened at a marked position, so only the first length is the file's own.
    override fun opened(length: Long) { if (this.length == C.LENGTH_UNSET.toLong()) this.length = length }
    override fun lastPlaceUs(untilUs: Long) = untilUs
    override fun declaredEnd(): FileEnd = if (length == C.LENGTH_UNSET.toLong()) FileEnd.Unknown else
        try { blocks(length).look("size", report) { declaredFileEnd(it) } } catch (_: IOException) { FileEnd.Unknown } catch (_: ReadLimit) { FileEnd.Unknown }
}

@UnstableApi
private class StreamPlace(val step: Long, val offset: Long, var blocks: StreamBlocks?)

// Only the loading thread may wait for the network, so a place is a marked position that is looked up when the stream opens there.
@UnstableApi
private class StreamPlaces(private val clusters: ClusterSeeker, private val listedDurationUs: Long, private val report: (String) -> Unit,
    private val blocks: () -> StreamBlocks) : SeekMap {
    @Volatile private var found: StreamPlace? = null
    @Volatile private var looking: Pair<Long, StreamBlocks>? = null

    override fun isSeekable() = true
    override fun getDurationUs() = clusters.durationUs ?: listedDurationUs
    override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint(timeUs, (timeUs / PLACE_STEP_US + 1) shl PLACE_SHIFT))

    fun at(marked: Long): StreamPlace? {
        val step = (marked ushr PLACE_SHIFT) - 1
        if (step < 0) return null
        return found?.takeIf { it.step == step } ?: find(step, looking?.takeIf { it.first == step }?.second ?: blocks())
    }

    fun find(step: Long, blocks: StreamBlocks): StreamPlace {
        if (step == 0L) return StreamPlace(step, clusters.first, blocks).also { found = it }
        looking = step to blocks
        val timeUs = step * PLACE_STEP_US
        val place = blocks.look("place", report) { clusters.before(it, timeUs) }
        if (timeUs - place.timeUs > FARTHEST_BEFORE_US) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        return StreamPlace(step, place.offset, blocks).also { found = it; looking = null }
    }
}

@UnstableApi
private class PlacedDataSource(private val source: DataSource, private val places: () -> StreamPlaces?) : DataSource by source {
    private var held: StreamPlace? = null
    private var placed: DataSpec? = null
    private var refused: IOException? = null
    private var read = 0L
    private val DataSpec.progressive get() = isFlagSet(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)

    // Media3 tries a failed open again where the read before the seek had stopped, so the failure waits for the first read.
    override fun open(dataSpec: DataSpec): Long {
        if (!dataSpec.progressive) return source.open(dataSpec)
        placed = dataSpec
        return try { open(places(), dataSpec) } catch (error: IOException) { refused = error; C.LENGTH_UNSET.toLong() }
    }

    private fun open(places: StreamPlaces?, dataSpec: DataSpec): Long {
        val place = places?.at(dataSpec.position) ?: return source.open(dataSpec)
        val start = place.offset + (dataSpec.position and (1L shl PLACE_SHIFT) - 1)
        val spec = dataSpec.buildUpon().setPosition(start).build()
        val blocks = place.blocks?.takeIf { dataSpec.length == C.LENGTH_UNSET.toLong() && it.holds(start) } ?: return source.open(spec)
        held = place
        placed = spec
        read = 0
        return blocks.length - start
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        refused?.let { throw it }
        val blocks = held?.blocks ?: return source.read(buffer, offset, length)
        val spec = requireNotNull(placed)
        val at = spec.position + read
        if (at >= blocks.length) return C.RESULT_END_OF_INPUT
        val copied = blocks.copy(at, buffer, offset, length)
        if (copied > 0) { read += copied; return copied }
        source.open(spec.subrange(read))
        held?.blocks = null
        held = null
        return source.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = source.uri ?: placed?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders
    override fun close() { held = null; placed = null; refused = null; source.close() }
}

@UnstableApi
internal class StreamBlocks(private val source: DataSource, private val uri: Uri, val length: Long, private val limit: Int = LOOKUP_BLOCKS) : ByteRanges {
    private val blocks = object : LinkedHashMap<Long, ByteArray>(KEPT_BLOCKS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>) = size > KEPT_BLOCKS
    }
    private var redirected = uri
    private var next = -1L
    private var together = 1
    var loaded = 0
        private set
    var requests = 0
        private set

    override suspend fun read(offset: Long, count: Int): ByteArray {
        val bytes = ByteArray(minOf(count.toLong(), length - offset).coerceAtLeast(0).toInt())
        var done = 0
        while (done < bytes.size) {
            val copied = copy(offset + done, bytes, done, bytes.size - done)
            if (copied == 0) load((offset + done) / BLOCK_BYTES) else done += copied
        }
        return bytes
    }

    fun <T> look(what: String, report: (String) -> Unit, look: suspend (StreamBlocks) -> T): T {
        val started = SystemClock.elapsedRealtime()
        val asked = requests
        val held = loaded
        return try { runBlocking { look(this@StreamBlocks) } } catch (_: InterruptedException) { throw InterruptedIOException() }
            finally { report("stream_${what}_ms=${SystemClock.elapsedRealtime() - started} stream_${what}_requests=${requests - asked} stream_${what}_kb=${(loaded - held) * BLOCK_BYTES / 1024}") }
    }

    fun holds(at: Long) = at / BLOCK_BYTES in blocks

    fun copy(at: Long, into: ByteArray, offset: Int, count: Int): Int {
        val block = blocks[at / BLOCK_BYTES] ?: return 0
        val from = (at % BLOCK_BYTES).toInt()
        return minOf(count, block.size - from).also { block.copyInto(into, offset, from, from + it) }
    }

    private fun load(index: Long) {
        if (loaded >= limit) throw ReadLimit()
        together = minOf(if (index == next) minOf(together * 2, MOST_TOGETHER) else 1, limit - loaded)
        next = index + together
        loaded += together
        requests++
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val start = index * BLOCK_BYTES
        val end = minOf(next * BLOCK_BYTES, length)
        try {
            source.open(DataSpec(redirected, start, end - start))
            if (source.responseHeaders.keys.none { it.equals("Content-Range", ignoreCase = true) }) throw IOException("no byte ranges")
            redirected = source.uri ?: uri
            for (at in start until end step BLOCK_BYTES) blocks[at / BLOCK_BYTES] = block(minOf(BLOCK_BYTES, end - at).toInt())
        } catch (error: IOException) { redirected = uri; throw error }
        finally { source.close() }
    }

    private fun block(size: Int): ByteArray {
        val bytes = ByteArray(size)
        var at = 0
        while (at < size) {
            val read = source.read(bytes, at, size - at)
            if (read == C.RESULT_END_OF_INPUT) throw EOFException()
            at += read
        }
        return bytes
    }
}

private const val BLOCK_BYTES = 256L * 1024
private const val MOST_TOGETHER = 4
private const val KEPT_BLOCKS = 32
private const val LOOKUP_BLOCKS = 128
private const val LAST_BLOCK_BYTES = 2L shl 20
private const val PLACE_SHIFT = 40
private const val PLACE_STEP_US = 100_000L
