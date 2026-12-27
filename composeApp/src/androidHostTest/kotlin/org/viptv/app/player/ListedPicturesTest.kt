package org.viptv.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.viptv.app.downloads.MatroskaFile.hex
import org.viptv.app.downloads.MatroskaFile.number
import org.viptv.app.player.Mp4File.RATE
import org.viptv.app.player.Mp4File.SAMPLE

@UnstableApi
class ListedPicturesTest : SeekingTest() {
    @get:Rule val folder = TemporaryFolder()

    @Test fun aPictureThisDeviceCannotDecodeNeverCountsAsStarted() = neverStart(mapOf(
        "film.mkv" to film(Index.Listed, seconds = SECONDS, picture = "V_VP8"),
        "film.mp4" to Mp4File.of(SECONDS, indexFirst = true, picture = "s263"),
    )) { assertTrue(player.currentTracks.containsType(C.TRACK_TYPE_VIDEO)) }

    @Test fun aPictureInAFormatThePlayerDoesNotKnowNeverCountsAsStarted() = neverStart(mapOf(
        "film.mkv" to film(Index.Listed, seconds = SECONDS, picture = "V_MPEG1"),
        "film.mp4" to Mp4File.of(SECONDS, indexFirst = true, picture = "apcn"),
        "fragments.mp4" to FragmentedMp4File.of(SECONDS, FragmentedMp4File.Index.First, picture = "apcn"),
        "film.ts" to TransportStreamFile.of(0 until SECONDS, picture = 0x01),
        "film.avi" to avi(picture = "DIV3"),
    )) { assertTrue(player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO) && !player.currentTracks.containsType(C.TRACK_TYPE_VIDEO)) }

    @Test fun soundThisDeviceCannotDecodeNeverCountsAsStarted() {
        forgetCodecs()
        neverStart(mapOf("sound.mkv" to film(Index.Listed, seconds = SECONDS))) { assertTrue(!player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) }
    }

    private fun neverStart(kinds: Map<String, ByteArray>, check: Playing.() -> Unit) {
        val wrong = kinds.mapNotNull { (name, content) ->
            facts.clear()
            val file = folder.newFile(name).apply { writeBytes(content) }
            runCatching {
                plays(Uri.fromFile(file).toString(), startMillis = 0) {
                    check()
                    playsTo(3_000)
                    assertEquals(emptyList(), startedAt())
                }
            }.exceptionOrNull()?.let { "$name: ${it.message}" }
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n", prefix = "\n"))
    }

    private fun avi(picture: String): ByteArray {
        val header = chunk("avih", little(1_000_000) + ByteArray(12) + little(SECONDS) + ByteArray(4) + little(2) + ByteArray(28))
        val pictures = list("strl", stream("vids"), chunk("strf", little(40) + little(16) + little(16) + number(0, 4) + picture.encodeToByteArray() + ByteArray(20)))
        val sound = list("strl", stream("auds"), chunk("strf", little(0x100FF) + little(RATE) + little(SAMPLE) + little(0x100001) + hex("02001588")))
        val media = (0 until SECONDS).flatMap { listOf(chunk("00dc", ByteArray(40)), chunk("01wb", ByteArray(SAMPLE))) }
        return chunk("RIFF", "AVI ".encodeToByteArray() + list("hdrl", header, pictures, sound) + list("movi", *media.toTypedArray()))
    }

    private fun stream(kind: String) = chunk("strh", kind.encodeToByteArray() + ByteArray(16) + little(1) + little(1) + ByteArray(4) + little(SECONDS) + ByteArray(20))

    private fun list(type: String, vararg content: ByteArray) = chunk("LIST", type.encodeToByteArray() + content.asList().joined())

    private fun chunk(type: String, content: ByteArray) = type.encodeToByteArray() + little(content.size) + content

    private fun little(value: Int) = number(value, 4).reversedArray()
}

private const val SECONDS = 20
