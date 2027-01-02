package org.viptv.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveHeldReadTest {
    private val notes = mutableListOf<String>()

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
}
