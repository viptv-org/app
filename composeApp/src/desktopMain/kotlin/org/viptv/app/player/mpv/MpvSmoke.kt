package org.viptv.app.player.mpv

import com.sun.jna.Memory
import com.sun.jna.NativeLibrary
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.player.PlaybackInput
import java.awt.Desktop
import java.nio.file.Files
import java.nio.file.Path

private fun createSwRenderContext(session: MpvSession): Pointer = MpvParams().use { p ->
    p.add(1, p.text("sw"))
    val result = PointerByReference()
    mpvCheck(session.api.mpv_render_context_create(result, session.handle, p.pointer()))
    requireNotNull(result.value)
}

private fun renderFrame(session: MpvSession, context: Pointer, width: Int, height: Int, buffer: Memory): Int {
    val stride = (width * 4 + 63) and -64
    return MpvParams().use { p ->
        p.add(17, p.memory(8).also { it.setInt(0, width); it.setInt(4, height) })
        p.add(18, p.text("rgb0")); p.add(19, p.long(stride.toLong()))
        p.add(20, buffer); p.add(12, p.int(0))
        session.api.mpv_render_context_render(context, p.pointer())
    }
}

private fun hasPicture(buffer: Memory, width: Int, height: Int): Boolean {
    for (pixel in 0 until width * height) {
        if (buffer.getInt(pixel * 4L) and 0xFFFFFF != 0) return true
    }
    return false
}

private suspend fun playFixture(media: String) {
    val session = MpvSession(PlaybackInput("mpv-packaging", "about:blank"))
    val context = createSwRenderContext(session)
    try {
        session.command("loadfile", media, "replace")
        withTimeout(20_000) { session.state.first { it.loaded || it.error != null } }
        check(session.state.value.error == null) { "fixture failed to load: ${session.state.value.error}" }
        withTimeout(20_000) { session.state.first { it.width > 0 || it.error != null } }
        check(session.state.value.error == null) { "fixture has no video: ${session.state.value.error}" }
        session.property("pause", "no")
        val width = 64
        val height = 64
        val buffer = Memory((width * 4 * height).toLong())
        var frames = 0
        var picture = false
        val deadline = System.nanoTime() + 20_000_000_000L
        while (System.nanoTime() < deadline && !(frames >= 2 && picture)) {
            session.state.value.error?.let { error("fixture playback failed: $it") }
            if (session.api.mpv_render_context_update(context) and 1L != 0L) {
                buffer.clear()
                mpvCheck(renderFrame(session, context, width, height, buffer))
                frames++
                if (hasPicture(buffer, width, height)) picture = true
            }
            delay(10)
        }
        check(frames >= 1 && picture) { "fixture produced no picture frame (frames=$frames, picture=$picture)" }
    } finally {
        session.api.mpv_render_context_free(context)
        session.closeAfterRenderer()
        withTimeoutOrNull(5_000) { session.closed.await() }
    }
}

internal fun verifyPackagedMpv() = runBlocking {
    repeat(4) {
        val session = MpvSession(PlaybackInput("mpv-packaging", "about:blank"))
        try {
            MpvParams().use { p ->
                p.add(1, p.text("sw"))
                val result = PointerByReference()
                mpvCheck(session.api.mpv_render_context_create(result, session.handle, p.pointer()))
                session.api.mpv_render_context_free(requireNotNull(result.value))
            }
        } finally { session.closeAfterRenderer() }
        withTimeout(5_000) { session.closed.await() }
    }
    if (Platform.isLinux()) check(runCatching { NativeLibrary.getProcess().getGlobalVariableAddress("mpv_create") }.isFailure) {
        "libmpv symbols are visible to host libraries"
    }
    if (System.getenv("VIPTV_MPV_SMOKE_DESKTOP") == "1") {
        check(Desktop.isDesktopSupported()) { "AWT desktop integration is unavailable after loading mpv" }
        check(Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) { "the browser is unavailable after loading mpv" }
    }
    System.getenv("VIPTV_MPV_SMOKE_MEDIA")?.takeIf { it.isNotBlank() }?.let { playFixture(it) }
    Files.writeString(Path.of(requireNotNull(System.getenv("VIPTV_MPV_SMOKE_TEST"))), "verified-mpv-runtime")
}
