package org.viptv.app

import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.*
import org.viptv.app.guardrails.RealPlayerTest
import org.viptv.app.player.ErrorSlateDetector
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.SlateSampleHeight
import org.viptv.app.player.SlateSampleWidth
import org.viptv.app.player.mpv.MpvLocale
import org.viptv.app.player.mpv.MpvNative
import org.viptv.app.player.mpv.MpvParams
import org.viptv.app.player.mpv.MpvSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RealPlayerTest
class ErrorSlateClipTest {
    private val api = MpvNative.api
    private val width = 640
    private val height = 360
    private val stride = (width * 4 + 63) and -64
    private val bars = listOf(0xC0C0C0, 0xC0C000, 0x00C0C0, 0x00C000, 0xC000C0, 0xC00000, 0x0000C0)

    @Test fun aSlateVideoIsReportedAndAMovingOrSlowSceneNeverIs() = runBlocking {
        MpvLocale.requireNumericCLocale()
        assertEquals(true, detect { _, x, y ->
            if (x in 160..480 && y in 150..190) 0xf0f0f0 else 0x101418
        }, "a bright caption on a dark still")
        assertEquals(false, detect { _, _, _ -> 0x101418 }, "blank capture")
        assertEquals(false, detect { frame, x, y -> (x + y + 5 * frame and 0xFF) * 0x010101 }, "a moving test pattern")
        assertEquals(false, detect { frame, x, _ -> bars[(x + frame / 4) * bars.size / 800] }, "a slow pan over a still shot")
    }

    private suspend fun detect(colour: (frame: Int, x: Int, y: Int) -> Int): Boolean {
        val clip = rawClip(width, height, framesPerSecond = 2, seconds = 40, colour)
        val session = MpvSession(PlaybackInput("slate-clip", clip.path))
        val context = MpvParams().use { p ->
            p.add(1, p.text("sw"))
            PointerByReference().also { check(api.mpv_render_context_create(it, session.handle, p.pointer()) >= 0) }.value
        }
        val detector = ErrorSlateDetector()
        var sampled = false
        var reported = false
        try {
            session.property("hwdec", "no")
            session.property("aid", "no")
            session.command("loadfile", clip.path, "replace")
            session.property("pause", "no")
            // 20 s of the clip in 2.5 s of wall clock: the sample points are the clip's own clock.
            session.property("speed", "8")
            val deadline = System.nanoTime() + 20_000_000_000L
            while (!detector.done && System.nanoTime() < deadline) {
                val position = ((number(session, "time-pos") ?: 0.0) * 1000).toLong()
                val duration = number(session, "duration")?.let { (it * 1000).toLong() }
                if (!detector.due(position, duration)) { Thread.sleep(2); continue }
                val gray = render(context)
                if (gray == null) { Thread.sleep(2); continue }
                sampled = true
                if (detector.take(position, duration, gray, lowBitrate = false)) reported = true
            }
            assertTrue(detector.done, "the clip gave all three samples")
        } finally {
            api.mpv_render_context_free(context)
            session.closeAfterRenderer()
            withTimeout(WAIT_TIMEOUT) { session.closed.await() }
            clip.delete()
        }
        assertTrue(sampled, "the clip produced samples")
        return reported
    }

    private fun render(context: Pointer): ByteArray? {
        if (api.mpv_render_context_update(context) and 1L == 0L) return null
        val data = Data.makeUninitialized(Math.multiplyExact(stride, height))
        MpvParams().use { p ->
            p.add(17, p.memory(8).also { it.setInt(0, width); it.setInt(4, height) })
            p.add(18, p.text("rgb0")); p.add(19, p.long(stride.toLong()))
            p.add(20, Pointer(data.writableData())); p.add(12, p.int(0))
            check(api.mpv_render_context_render(context, p.pointer()) >= 0)
        }
        Image.makeRaster(ImageInfo(width, height, ColorType.RGB_888X, ColorAlphaType.OPAQUE), data, stride).use { image ->
            Bitmap().use { bitmap ->
                bitmap.allocPixels(ImageInfo(SlateSampleWidth, SlateSampleHeight, ColorType.GRAY_8, ColorAlphaType.OPAQUE))
                val pixmap = bitmap.peekPixels() ?: return null
                image.scalePixels(pixmap, SamplingMode.LINEAR, true)
                return bitmap.readPixels()
            }
        }
    }

    private fun number(session: MpvSession, name: String): Double? =
        session.api.mpv_get_property_string(session.handle, name)?.let { pointer ->
            try { pointer.getString(0, "UTF-8").toDoubleOrNull() } finally { session.api.mpv_free(pointer) }
        }
}