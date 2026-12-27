package org.viptv.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.viptv.app.downloads.MatroskaFile.element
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

    @Test fun aSoundFileWithACoverStartsWhenItsSoundDoes() {
        val attachment = element("1941A469", element("61A7", element("466E", "cover.gif".encodeToByteArray()) + element("4660", "image/gif".encodeToByteArray()) + element("465C", COVER)))
        val metadata = Mp4File.box("udta", Mp4File.box("meta", number(0, 4), Mp4File.box("hdlr", number(0, 8) + "mdir".encodeToByteArray() + ByteArray(13)),
            Mp4File.box("ilst", Mp4File.box("covr", Mp4File.box("data", number(13, 4) + number(0, 4) + COVER)))))
        val wrong = played(mapOf(
            "attached.mka" to film(Index.Listed, seconds = SECONDS, extra = attachment),
            "listed.m4a" to Mp4File.of(SECONDS, indexFirst = true, extra = metadata),
            "chapter-pictures.m4b" to Mp4File.of(SECONDS, indexFirst = true, picture = "jpeg"),
            "tagged.aac" to tag() + unseekable(),
        )) { assertEquals(listOf(0L), startedAt()) }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n", prefix = "\n"))
    }

    private fun neverStart(kinds: Map<String, ByteArray>, check: Playing.() -> Unit) {
        val wrong = played(kinds) {
            check()
            playsTo(3_000)
            assertEquals(emptyList(), startedAt())
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n", prefix = "\n"))
    }

    private fun played(kinds: Map<String, ByteArray>, check: Playing.() -> Unit) = kinds.mapNotNull { (name, content) ->
        facts.clear()
        val file = folder.newFile(name).apply { writeBytes(content) }
        runCatching { plays(Uri.fromFile(file).toString(), startMillis = 0, check) }.exceptionOrNull()?.let { "$name: ${it.message}" }
    }

    private fun tag(): ByteArray {
        val picture = "APIC".encodeToByteArray() + number(COVER.size + 13, 4) + ByteArray(3) + "image/gif".encodeToByteArray() + hex("000300") + COVER
        return "ID3".encodeToByteArray() + hex("030000") + number(picture.size, 4) + picture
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
private val COVER = hex("47494638396101000100800000000000FFFFFF21F90401000000002C00000000010001000002024401003B")
