package org.viptv.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.viptv.app.RecordedList

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveHeldReadTest {
    private val notes = RecordedList<String>()

    private class QuietServer(private val before: ByteArray, private val after: ByteArray, private val quietMillis: Long) : DataSource {
        private val busy = AtomicBoolean()
        private var at = 0
        override fun open(dataSpec: DataSpec) = C.LENGTH_UNSET.toLong()
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            check(busy.compareAndSet(false, true)) { "two reads at once" }
            try {
                if (at == before.size) Thread.sleep(quietMillis)
                val (part, from) = if (at < before.size) before to at else after to at - before.size
                val count = minOf(length, part.size - from)
                if (count == 0) return C.RESULT_END_OF_INPUT
                part.copyInto(buffer, offset, from, from + count)
                at += count
                return count
            } finally { busy.set(false) }
        }
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun getUri(): Uri? = null
        override fun close() = Unit
    }

    @Test fun heldSecondsAndWhatFollowsAQuietSpellArriveWholeAndInOrder() {
        val shown = PictureStream.of(1_000.0, 1_040.0)
        val last = LastLivePicture()
        TransportTimes().apply { read(shown, 0, shown.size) }.let { last.set(checkNotNull(it.newest), 0, it.track.pictures, it.track.kept()) }
        val before = PictureStream.of(1.0, 11.0, content = 2_000.0)
        val after = PictureStream.of(11.0, 31.0, content = 2_010.0)
        val source = LiveConnections({ QuietServer(before, after, quietMillis = 6_000) }, last, PlaybackStats(), { notes += it }).sources.createDataSource()
        source.open(DataSpec(Uri.parse("http://channel.test/live")))
        val passed = ByteArrayOutputStream()
        val buffer = ByteArray(5_000)
        while (true) { val count = source.read(buffer, 0, buffer.size); if (count == C.RESULT_END_OF_INPUT) break; passed.write(buffer, 0, count) }
        source.close()
        assertContentEquals(before + after, passed.toByteArray())
        assertEquals(1, notes.size)
        assertEquals(listOf("end=eof", "did=no_match", "bytes=${before.size + after.size}"), listOf("end=\\w+", "did=\\w+", "bytes=\\d+").map { Regex(it).find(notes.single())?.value })
    }

    private class Lines(private val quiet: ByteArray, private val next: ByteArray) {
        val goesOn = CountDownLatch(1)
        val firstClosed = CountDownLatch(1)
        val listened = RecordedList<TransferListener>()
        private var opened = 0

        inner class Line : DataSource {
            @Volatile private var line: Int? = null
            private var at = 0
            override fun open(dataSpec: DataSpec): Long { line = opened++; at = 0; return C.LENGTH_UNSET.toLong() }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val current = line ?: throw IOException("closed")
                val bytes = if (current == 0) quiet else next
                if (at == bytes.size) { if (current == 0) goesOn.await(); return C.RESULT_END_OF_INPUT }
                val count = minOf(length, bytes.size - at)
                bytes.copyInto(buffer, offset, at, at + count)
                at += count
                return count
            }
            override fun addTransferListener(transferListener: TransferListener) { listened += transferListener }
            override fun getUri(): Uri? = null
            override fun close() { line = null; firstClosed.countDown() }
        }
    }

    @Test fun aConnectionOpenedWhileTheLastReadStillWaitsIsNotClosedWithIt() {
        val shown = PictureStream.of(1_000.0, 1_040.0)
        val last = LastLivePicture()
        TransportTimes().apply { read(shown, 0, shown.size) }.let { last.set(checkNotNull(it.newest), 0, it.track.pictures, it.track.kept()) }
        val quiet = PictureStream.of(1.0, 11.0, content = 2_000.0)
        val next = PictureStream.of(1_041.0, 1_061.0)
        val lines = Lines(quiet, next)
        val listener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) = Unit
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        }
        val source = LiveConnections({ lines.Line() }, last, PlaybackStats(), { notes += it }).sources.createDataSource()
        source.addTransferListener(listener)
        val spec = DataSpec(Uri.parse("http://channel.test/live"))
        val buffer = ByteArray(5_000)
        source.open(spec)
        var given = 0
        while (given < quiet.size) given += source.read(buffer, 0, buffer.size)
        source.close()
        source.open(spec)
        lines.goesOn.countDown()
        assertTrue(lines.firstClosed.await(5, TimeUnit.SECONDS))
        val passed = ByteArrayOutputStream()
        while (true) { val count = source.read(buffer, 0, buffer.size); if (count == C.RESULT_END_OF_INPUT) break; passed.write(buffer, 0, count) }
        source.close()
        assertContentEquals(next, passed.toByteArray())
        assertEquals(setOf<TransferListener>(listener), lines.listened.toSet())
    }
}
