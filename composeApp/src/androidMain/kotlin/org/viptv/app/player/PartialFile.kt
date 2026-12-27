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
import androidx.media3.extractor.ConstantBitrateSeekMap
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.PsExtractor
import androidx.media3.extractor.ts.TsExtractor
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import org.viptv.app.downloads.FileEnd
import org.viptv.app.downloads.MatroskaSeeking
import org.viptv.app.downloads.SeekPlace
import org.viptv.app.downloads.declaredFileEnd

internal class ReachedEnd(val millis: Long, val cut: Boolean)

// Media3's clock runs on to the listed length after the last sample, so the end of what was read has to stop it.
@UnstableApi
internal abstract class SourceEnd {
    @Volatile var reached: ReachedEnd? = null
        private set
    var seekMap: SeekMap? = null
    var lengthIsItsLastClock = false
    var clockRestarted = false
    private val declaredSize by lazy(::declaredSize)
    private val size get() = if (clockRestarted && lengthIsItsLastClock) FileSize.Whole else declaredSize
    protected abstract val length: Long
    protected open val declaredUs: Long? get() = seekMap?.takeUnless { it is ConstantBitrateSeekMap }?.durationUs?.takeIf { it != C.TIME_UNSET }

    protected abstract fun declaredEnd(): FileEnd
    protected abstract fun lastPlaceUs(untilUs: Long): Long
    open fun opened(length: Long) = Unit

    fun ended(startedAtUs: Long, readUntilUs: Long?, unseenUs: Long, damaged: Boolean) {
        val millis = maxOf((readUntilUs ?: lastPlaceUs(startedAtUs)) / 1_000, reached?.millis ?: 0)
        val declared = declaredUs?.let { it / 1_000 }
        val near = declared != null && declared - millis < CUT_SHORT_MILLIS
        reached = ReachedEnd(millis, cut = unseenUs / 1_000 >= CUT_SHORT_MILLIS || !near && endsAtACut(millis, declared, size, damaged))
    }

    private fun declaredSize(): FileSize = when (val end = declaredEnd()) {
        is FileEnd.Declared -> if (end.end > length) FileSize.RunsPast else FileSize.Whole
        FileEnd.MissingIndex, FileEnd.Unknown -> FileSize.Undeclared
    }
}

@UnstableApi
internal class LocalFileEnd(private val file: File, private val matroska: MatroskaSeeking?) : SourceEnd() {
    override val length get() = file.length()
    override val declaredUs get() = if (matroska != null) matroska.declaredUs else super.declaredUs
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

    override fun lastPlaceUs(untilUs: Long): Long {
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

    override fun declaredEnd() = file.ranges { declaredFileEnd(it) }
}

@UnstableApi
internal open class SourceEndExtractor(private val extractor: Extractor, private val end: SourceEnd) : Extractor by extractor {
    protected var opened = false
        private set
    protected var startedAtUs = 0L
        private set
    protected var readUntilUs: Long? = null
        private set
    protected var readable = 0L
        private set
    private var samples = 0
    private val timed = CopyOnWriteArrayList<TimedTrack>()
    protected val unseenUs get() = timed.maxOfOrNull { it.unseenUs } ?: 0

    override fun init(output: ExtractorOutput) = extractor.init(object : ExtractorOutput by output {
        override fun track(id: Int, type: Int): TrackOutput = output.track(id, type).let {
            if (type == C.TRACK_TYPE_VIDEO || type == C.TRACK_TYPE_AUDIO) TimedTrack(it).also(timed::add) else it
        }
        override fun seekMap(seekMap: SeekMap) {
            opened = true
            end.seekMap = seekMap
            end.lengthIsItsLastClock = extractor.underlyingImplementation.let { it is TsExtractor || it is PsExtractor }
            output.seekMap(seekMap)
        }
    })

    override fun seek(position: Long, timeUs: Long) {
        startedAtUs = timeUs
        readUntilUs = null
        timed.forEach(TimedTrack::startsAgain)
        readable = position
        extractor.seek(position, timeUs)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        end.opened(input.length)
        val before = samples
        val result = extractor.read(input, seekPosition)
        if (samples > before) readable = input.position
        if (result == Extractor.RESULT_END_OF_INPUT && opened) end.ended(startedAtUs, readUntilUs, unseenUs, damaged = false)
        return result
    }

    override fun getSniffFailureDetails() = extractor.sniffFailureDetails
    override fun getUnderlyingImplementation(): Extractor = extractor.underlyingImplementation

    private inner class TimedTrack(private val track: TrackOutput) : TrackOutput by track {
        private var last: Long? = null
        private var latest = 0L
        private var clockWentBack = false
        var unseenUs = 0L
            private set

        fun startsAgain() { last = null; clockWentBack = false; unseenUs = 0 }

        private fun follow(timeUs: Long) {
            val before = last ?: timeUs.also { latest = it }
            clockWentBack = if (clockWentBack) timeUs <= latest else latest - timeUs >= CUT_SHORT_MILLIS * 1_000
            if (clockWentBack) end.clockRestarted = true
            if (clockWentBack && abs(timeUs - before) < CUT_SHORT_MILLIS * 1_000) unseenUs += timeUs - before
            latest = maxOf(latest, timeUs)
            last = timeUs
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            samples++
            readUntilUs = maxOf(readUntilUs ?: timeUs, timeUs)
            follow(timeUs)
            track.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        }
        override fun durationUs(durationUs: Long) = track.durationUs(durationUs)
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean) = track.sampleData(input, length, allowEndOfInput)
        override fun sampleData(data: ParsableByteArray, length: Int) = track.sampleData(data, length)
    }
}

@UnstableApi
internal class PartialFileExtractor(private val extractor: Extractor, private val end: LocalFileEnd) : SourceEndExtractor(extractor, end) {
    private var tried = SeekPlace(0, -1)

    override fun seek(position: Long, timeUs: Long) {
        tried = SeekPlace(0, -1)
        super.seek(position, timeUs)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
        try { super.read(input, seekPosition) }
        catch (error: InterruptedIOException) { throw error }
        catch (error: Exception) { if (opened) goOnBehind(seekPosition, error) else throw error }

    private fun goOnBehind(seekPosition: PositionHolder, damage: Exception): Int {
        val timeUs = maxOf(readUntilUs ?: startedAtUs, tried.timeUs)
        val place = try { end.after(maxOf(readable, tried.offset + 1), timeUs) }
            catch (error: InterruptedIOException) { throw error }
            catch (_: InterruptedException) { throw InterruptedIOException() }
            catch (_: IOException) { null }
        if (place == null) {
            if (!end.readable) throw damage
            end.damaged(timeUs, timeUs)
            end.ended(startedAtUs, readUntilUs, unseenUs, damaged = true)
            return Extractor.RESULT_END_OF_INPUT
        }
        end.damaged(timeUs, place.timeUs)
        tried = place
        extractor.seek(place.offset, place.timeUs)
        seekPosition.position = place.offset
        return Extractor.RESULT_SEEK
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
