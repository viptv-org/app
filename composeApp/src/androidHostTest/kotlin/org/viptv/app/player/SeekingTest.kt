package org.viptv.app.player

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.time.Duration
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaCodecList
import org.viptv.app.RecordedList
import org.viptv.app.downloads.MatroskaFile
import org.viptv.app.downloads.MatroskaFile.element
import org.viptv.app.downloads.MatroskaFile.hex
import org.viptv.app.downloads.MatroskaFile.number

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
abstract class SeekingTest {
    protected val lines = RecordedList<String>()
    internal val facts = RecordedList<PlayerFact>()
    @Volatile protected var noted: (String) -> Unit = {}

    @Before fun codecs() { decodeAac() }
    @After fun forgetCodecs() { ShadowMediaCodecList.reset(); androidx.media3.exoplayer.mediacodec.MediaCodecUtil.clearDecoderInfoCache() }

    internal class Playing(val input: PlaybackInput, val session: AndroidPlaybackSession, val scope: CoroutineScope) {
        val player get() = session.player
        // A skip lands inside what the player has read ahead, so every step waits until it reads no further.
        private val settled get() = player.playbackState == Player.STATE_READY && !player.isLoading
        fun ready() = idleUntil { settled && !player.currentTracks.isEmpty }
        fun lands(positionMillis: Long) = idleUntil { settled && player.currentPosition == positionMillis }
        fun asks(command: PlayerCommand) {
            val asked = scope.launch { session.command(command) }
            idleUntil { asked.isCompleted }
        }
        fun seeks(positionMillis: Long) { asks(PlayerCommand.Seek(positionMillis)); lands(positionMillis) }
        fun playsUntil(condition: () -> Boolean) = playsUntil(stepMillis = 50, condition)
        fun playsUntil(stepMillis: Long, condition: () -> Boolean) {
            player.play()
            idleUntil(stepMillis = stepMillis) { session.progress(); condition() }
        }
        fun playsTo(positionMillis: Long) = playsUntil { player.currentPosition >= positionMillis }
        fun idleUntil(seconds: Int = 20, stepMillis: Long = 50, condition: () -> Boolean) {
            val deadline = System.currentTimeMillis() + seconds * 1_000
            while (!condition()) {
                check(System.currentTimeMillis() < deadline) { "state=${player.playbackState} at ${player.currentPosition}: ${player.playerError?.cause}" }
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(stepMillis)); Thread.sleep(10)
            }
        }
    }

    internal fun plays(uri: String, startMillis: Long, check: Playing.() -> Unit) = opens(uri, startMillis) { ready(); check() }

    internal fun opens(uri: String, startMillis: Long, listedMillis: Long? = null, fails: Boolean = false, live: Boolean = false, check: Playing.() -> Unit) {
        val scope = CoroutineScope(Dispatchers.Main)
        val input = PlaybackInput("media", uri, positionMillis = startMillis, durationMillis = listedMillis, live = live, diagnostics = { lines += it; noted(it) })
        val session = AndroidPlaybackSession(RuntimeEnvironment.getApplication(), input, scope) { facts += it }
        try {
            session.open(paused = true)
            Playing(input, session, scope).check()
            assertEquals(fails, session.player.playerError != null, "${session.player.playerError}")
        } finally { session.close(); scope.cancel() }
    }

    protected fun restarts() = lines.snapshot().mapNotNull { it.substringAfter("device_restart_ms=", "").toLongOrNull() }
    internal fun failures() = facts.snapshot().filter { it == PlayerFact.Failed || it == PlayerFact.Stuck || it == PlayerFact.Undecodable }

    internal fun startedAt(): List<Long> = facts.snapshot().let { all ->
        all.indices.filter { all[it] is PlayerFact.Presentation }.map { all.take(it).filterIsInstance<PlayerFact.Progress>().last().positionMillis }
    }

    protected enum class Index { None, Unlisted, Listed }

    protected fun film(index: Index, missingAtSecond: Int? = null, filled: Boolean = missingAtSecond != null,
        headerMillis: Int? = 120_000, sized: Boolean = false, cutAtSecond: Int? = null, zeroedSeconds: IntRange? = null, seconds: Int = 120, picture: String? = null, extra: ByteArray = ByteArray(0)): ByteArray {
        fun list(cuesAt: Int) = if (index != Index.Listed) ByteArray(0) else
            element("114D9B74", element("4DBB", element("53AB", hex("1C53BB6B")) + element("53AC", number(cuesAt, 4))))
        val clusters = (0 until seconds).map { cluster(it, filled) }
        val header = header(headerMillis, picture) + extra
        val opening = list(cuesAt = list(0).size + header.size + clusters.sumOf { it.size }) + header
        val starts = clusters.runningFold(opening.size) { at, cluster -> at + cluster.size }
        val cues = element("1C53BB6B", (0 until seconds step 5).fold(ByteArray(0)) { points, second ->
            points + element("BB", element("B3", number(second * 1_000, 4)) + element("B7", element("F7", number(1, 1)) + element("F1", number(starts[second], 4))))
        })
        val media = clusters.foldIndexed(opening) { second, media, cluster ->
            media + when (second) {
                missingAtSecond -> cluster.copyOf(cluster.size - 203)
                in zeroedSeconds ?: IntRange.EMPTY -> ByteArray(cluster.size)
                else -> cluster
            }
        }
        val file = MatroskaFile.EBML + MatroskaFile.segment(media + (if (index == Index.None) ByteArray(0) else cues), sized)
        return cutAtSecond?.let { file.copyOf(file.size - media.size - (if (index == Index.None) 0 else cues.size) + starts[it] + CUT_INSIDE_A_CLUSTER) } ?: file
    }

    protected fun header(durationMillis: Int?, picture: String? = null): ByteArray {
        val info = element("1549A966", element("2AD7B1", number(1_000_000, 4)) +
            (durationMillis?.let { element("4489", number(it.toFloat().toRawBits(), 4)) } ?: ByteArray(0)))
        val sound = element("D7", number(1, 1)) + element("73C5", number(1, 1)) + element("83", number(2, 1)) +
            element("86", "A_AAC".encodeToByteArray()) + element("63A2", hex("1588")) +
            element("E1", element("B5", number(8_000f.toRawBits(), 4)) + element("9F", number(1, 1)))
        val pictures = picture?.let { MatroskaFile.entry(1, extra = element("D7", number(2, 1)) + element("73C5", number(2, 1)) + element("86", it.encodeToByteArray())) }
        return info + MatroskaFile.tracks(element("AE", sound) + (pictures ?: ByteArray(0)))
    }

    protected fun cluster(second: Int, filled: Boolean): ByteArray = element("1F43B675", element("E7", number(second * 1_000, 4)) +
        element("A3", hex("81000080") + number(second, 2) + ByteArray(398)) + (if (filled) element("EC", ByteArray(40_000)) else ByteArray(0)))

    protected fun unseekable(): ByteArray {
        val length = 107
        val header = hex("FFF16C") + byteArrayOf(0x40, (length shr 3).toByte(), (((length and 7) shl 5) or 0x1F).toByte(), 0xFC.toByte())
        return (0 until 900).fold(ByteArray(0)) { file, _ -> file + header + ByteArray(length - header.size) }
    }
}

private const val CUT_INSIDE_A_CLUSTER = 100
