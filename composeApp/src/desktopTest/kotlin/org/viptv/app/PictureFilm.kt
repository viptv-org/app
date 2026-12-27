package org.viptv.app

import org.viptv.app.downloads.MatroskaFile
import org.viptv.app.downloads.MatroskaFile.element
import org.viptv.app.downloads.MatroskaFile.hex
import org.viptv.app.downloads.MatroskaFile.number
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

internal const val KEYFRAME_SECONDS = 10

internal class PictureFilm(private val placeSeconds: Int, seconds: Int = 120, private val picture: Boolean = true, private val sound: Boolean = true, private val hdr: Boolean = false,
    private val codec: String = "V_MJPEG", private val cover: Boolean = false) {
    private val clusters = (0 until seconds).map(::cluster)
    private val head = element("1549A966", element("2AD7B1", number(1_000_000, 3)) + element("4489", number((seconds * 1_000f).toRawBits(), 4))) +
        MatroskaFile.tracks((if (picture) pictureTrack() else ByteArray(0)) + if (sound) soundTrack() else ByteArray(0)) +
        if (cover) coverFile() else ByteArray(0)
    private val opening = MatroskaFile.EBML + MatroskaFile.segment(head + places(head.size + places(0).size))
    val bytes = clusters.fold(opening) { film, cluster -> film + cluster }
    val headerBytes get() = opening.size

    fun byteAt(second: Int) = opening.size + clusters.take(second).sumOf { it.size }

    private fun cluster(second: Int) = element("1F43B675", element("E7", number(second * 1_000, 4)) + (0 until FRAMES_PER_SECOND).fold(ByteArray(0)) { blocks, frame ->
        val at = number(frame * 1_000 / FRAMES_PER_SECOND, 2)
        val key = if (second % KEYFRAME_SECONDS == 0 && frame == 0) "80" else "00"
        blocks + (if (picture) element("A3", hex("81") + at + hex(key) + if (second < placeSeconds) before else after) else ByteArray(0)) +
            if (sound) element("A3", hex("82") + at + hex("80") + ByteArray(16_000 / FRAMES_PER_SECOND)) else ByteArray(0)
    })

    private fun places(from: Int): ByteArray {
        var at = from
        return element("1C53BB6B", clusters.foldIndexed(ByteArray(0)) { second, cues, cluster ->
            val cue = if (second % KEYFRAME_SECONDS != 0) ByteArray(0) else element("BB", element("B3", number(second * 1_000, 4)) +
                element("B7", element("F7", number(if (picture) 1 else 2, 1)) + element("F1", number(at, 4))))
            at += cluster.size
            cues + cue
        })
    }

    private fun pictureTrack() = MatroskaFile.entry(1, extra = ids(1) + element("86", codec.encodeToByteArray()) +
        element("23E383", number(1_000_000_000 / FRAMES_PER_SECOND, 4)) + element("E0", element("B0", number(WIDTH, 2)) + element("BA", number(HEIGHT, 2)) +
            if (hdr) element("55B0", element("55B1", number(9, 1)) + element("55BA", number(16, 1)) + element("55BB", number(9, 1))) else ByteArray(0)))

    private fun soundTrack() = MatroskaFile.entry(2, extra = ids(2) + element("86", "A_PCM/INT/LIT".encodeToByteArray()) +
        element("E1", element("B5", number(8_000f.toRawBits(), 4)) + element("9F", number(1, 1)) + element("6264", number(16, 1))))

    private fun coverFile() = element("1941A469", element("61A7", element("466E", "cover.jpg".encodeToByteArray()) +
        element("4660", "image/jpeg".encodeToByteArray()) + element("46AE", number(1, 1)) + element("465C", after)))

    private fun ids(track: Int) = element("D7", number(track, 1)) + element("73C5", number(track, 1))

    private companion object {
        const val FRAMES_PER_SECOND = 5
        const val WIDTH = 64
        const val HEIGHT = 36
        val before = frame(Color.RED)
        val after = frame(Color.GREEN)

        fun frame(color: Color): ByteArray {
            val image = BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB)
            image.createGraphics().apply { this.color = color; fillRect(0, 0, WIDTH, HEIGHT); dispose() }
            return ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
        }
    }
}
