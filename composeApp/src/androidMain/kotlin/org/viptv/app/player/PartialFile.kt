package org.viptv.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.concurrent.CopyOnWriteArrayList
import org.viptv.app.downloads.FileEnd
import org.viptv.app.downloads.MatroskaSeeking
import org.viptv.app.downloads.SeekPlace
import org.viptv.app.downloads.declaredFileEnd
import org.viptv.app.downloads.range

internal class ReachedEnd(val millis: Long, val cut: Boolean)

@UnstableApi
internal class LocalFileEnd(private val file: File, private val matroska: MatroskaSeeking?) {
    @Volatile var reached: ReachedEnd? = null
        private set
    var seekMap: SeekMap? = null
    private val size by lazy(::declaredSize)
    private val damage = CopyOnWriteArrayList<LongRange>()
    val readable: Boolean get() = try { RandomAccessFile(file, "r").use { it.read() >= 0 } } catch (_: IOException) { false }

    fun after(offset: Long, timeUs: Long): SeekPlace? {
        if (matroska != null) return file.ranges { ranges ->
            matroska.after({ at, count -> if (Thread.currentThread().isInterrupted) throw InterruptedIOException(); ranges.read(at, count) }, offset)
        }
        val next = seekMap?.takeIf { it.isSeekable }?.getSeekPoints(timeUs)?.second ?: return null
        return SeekPlace(next.timeUs, next.position).takeIf { it.timeUs > timeUs && it.offset in offset until file.length() }
    }

    fun damaged(fromUs: Long, toUs: Long) { damage += fromUs / 1_000 - DAMAGE_REACH_MS..toUs / 1_000 + DAMAGE_REACH_MS }
    fun damagedAt(millis: Long): Boolean = damage.any { millis in it }

    fun ended(startedAtUs: Long, readUntilUs: Long?, damaged: Boolean) {
        val millis = maxOf((readUntilUs ?: lastPlaceUs(startedAtUs)) / 1_000, reached?.millis ?: 0)
        val declaredUs = if (matroska != null) matroska.declaredUs else seekMap?.durationUs?.takeIf { it != C.TIME_UNSET }
        reached = ReachedEnd(millis, cut = endsAtACut(millis, declaredUs?.let { it / 1_000 }, size, damaged))
    }

    private fun lastPlaceUs(untilUs: Long): Long {
        val places = seekMap ?: return 0
        val length = file.length()
        places.getSeekPoints(untilUs).first.takeIf { it.position < length }?.let { return it.timeUs }
        var inside = 0L
        var outside = untilUs
        while (outside - inside > PLACE_PRECISION_US) {
            val middle = (inside + outside) / 2
            if (places.getSeekPoints(middle).first.position < length) inside = middle else outside = middle
        }
        return places.getSeekPoints(inside).first.timeUs
    }

    private fun declaredSize(): FileSize = RandomAccessFile(file, "r").use { source ->
        when (val end = declaredFileEnd { offset, count -> source.range(offset, count) }) {
            is FileEnd.Declared -> if (end.end > source.length()) FileSize.RunsPast else FileSize.Whole
            FileEnd.MissingIndex, FileEnd.Unknown -> FileSize.Undeclared
        }
    }
}

@UnstableApi
internal class PartialFileExtractor(private val extractor: Extractor, private val end: LocalFileEnd) : Extractor by extractor {
    private var opened = false
    private var startedAtUs = 0L
    private var readUntilUs: Long? = null
    private var samples = 0
    private var readable = 0L
    private var tried = SeekPlace(0, -1)

    override fun init(output: ExtractorOutput) = extractor.init(object : ExtractorOutput by output {
        override fun track(id: Int, type: Int): TrackOutput = output.track(id, type).let {
            if (type == C.TRACK_TYPE_VIDEO || type == C.TRACK_TYPE_AUDIO) TimedTrack(it) else it
        }
        override fun seekMap(seekMap: SeekMap) {
            opened = true
            end.seekMap = seekMap
            output.seekMap(seekMap)
        }
    })

    override fun seek(position: Long, timeUs: Long) {
        startedAtUs = timeUs
        readUntilUs = null
        readable = position
        tried = SeekPlace(0, -1)
        extractor.seek(position, timeUs)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val before = samples
        val result = try { extractor.read(input, seekPosition) }
            catch (error: InterruptedIOException) { throw error }
            catch (error: Exception) { return if (opened) goOnBehind(seekPosition, error) else throw error }
        if (samples > before) readable = input.position
        if (result == Extractor.RESULT_END_OF_INPUT && opened) end.ended(startedAtUs, readUntilUs, damaged = false)
        return result
    }

    override fun getSniffFailureDetails() = extractor.sniffFailureDetails
    override fun getUnderlyingImplementation(): Extractor = extractor.underlyingImplementation

    private fun goOnBehind(seekPosition: PositionHolder, damage: Exception): Int {
        val timeUs = maxOf(readUntilUs ?: startedAtUs, tried.timeUs)
        val place = try { end.after(maxOf(readable, tried.offset + 1), timeUs) }
            catch (error: InterruptedIOException) { throw error }
            catch (_: InterruptedException) { throw InterruptedIOException() }
            catch (_: IOException) { null }
        if (place == null) {
            if (!end.readable) throw damage
            end.damaged(timeUs, timeUs)
            end.ended(startedAtUs, readUntilUs, damaged = true)
            return Extractor.RESULT_END_OF_INPUT
        }
        end.damaged(timeUs, place.timeUs)
        tried = place
        extractor.seek(place.offset, place.timeUs)
        seekPosition.position = place.offset
        return Extractor.RESULT_SEEK
    }

    private inner class TimedTrack(private val track: TrackOutput) : TrackOutput by track {
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            samples++
            readUntilUs = maxOf(readUntilUs ?: timeUs, timeUs)
            track.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        }
        override fun durationUs(durationUs: Long) = track.durationUs(durationUs)
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean) = track.sampleData(input, length, allowEndOfInput)
        override fun sampleData(data: ParsableByteArray, length: Int) = track.sampleData(data, length)
    }
}

@UnstableApi
internal class PartialFileSource(private val source: DataSource) : DataSource by source {
    private var behind: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        behind = null
        return try { source.open(dataSpec) } catch (error: DataSourceException) {
            if (error.reason != PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) throw error
            behind = dataSpec.uri
            0
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        if (behind != null) C.RESULT_END_OF_INPUT else source.read(buffer, offset, length)

    override fun getUri(): Uri? = behind ?: source.uri
    override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders
}

private const val PLACE_PRECISION_US = 1_000L
private const val DAMAGE_REACH_MS = 10_000L
