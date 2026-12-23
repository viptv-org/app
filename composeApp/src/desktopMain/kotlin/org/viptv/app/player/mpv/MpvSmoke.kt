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
import java.nio.file.StandardOpenOption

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

internal fun smokeMedia(value: String?): List<String> = value.orEmpty().split(';').map(String::trim).filter(String::isNotEmpty)

internal fun smokeReport(fields: List<Pair<String, String>>): String =
    fields.joinToString("\t") { (name, value) -> "$name=" + value.replace(Regex("[\\t\\n\\r]+"), " ") }

internal data class SmokePlayback(val media: String, val frames: Int, val picture: Boolean, val error: String)

internal fun smokeFailures(results: List<SmokePlayback>): List<String> = results.mapNotNull { result ->
    when {
        result.error.isNotEmpty() -> "${result.media}: ${result.error}"
        result.frames < 1 -> "${result.media}: produced no frames"
        !result.picture -> "${result.media}: produced no picture frame (frames=${result.frames})"
        else -> null
    }
}

private class FixturePlayback {
    var frames = 0
    var picture = false
    var width = 0
    var height = 0
    var hwdec = "no"
    var videoCodec = ""
    var audioCodec = ""
    var subtitle = ""
    var subtitleCodec = ""
    var gamma = ""
    var error = ""
}

private suspend fun playFixture(media: String): FixturePlayback {
    val session = MpvSession(PlaybackInput("mpv-packaging", "about:blank"))
    val context = createSwRenderContext(session)
    val playback = FixturePlayback()
    try {
        // The player disables subtitle tracks by default; a packaging fixture must prove libass and PGS render.
        session.property("sid", "auto")
        // A packaging host has no audio device, and mpv only starts the audio decoder once an output exists.
        session.property("ao", "null")
        session.command("loadfile", media, "replace")
        withTimeout(20_000) { session.state.first { it.loaded || it.error != null } }
        check(session.state.value.error == null) { "fixture failed to load: ${session.state.value.error}" }
        withTimeout(20_000) { session.state.first { it.width > 0 || it.error != null } }
        check(session.state.value.error == null) { "fixture has no video: ${session.state.value.error}" }
        playback.width = session.state.value.width
        playback.height = session.state.value.height
        session.property("pause", "no")
        val width = 256
        val height = 144
        val buffer = Memory((width * 4 * height).toLong())
        val deadline = System.nanoTime() + 20_000_000_000L
        while (System.nanoTime() < deadline && !(playback.frames >= 2 && playback.picture)) {
            session.state.value.error?.let { error("fixture playback failed: $it") }
            if (session.api.mpv_render_context_update(context) and 1L != 0L) {
                buffer.clear()
                mpvCheck(renderFrame(session, context, width, height, buffer))
                playback.frames++
                if (hasPicture(buffer, width, height)) playback.picture = true
            }
            delay(10)
        }
        playback.videoCodec = session.readText("current-tracks/video/codec").orEmpty()
        playback.audioCodec = session.readText("audio-codec-name").orEmpty()
        playback.subtitleCodec = session.readText("current-tracks/sub/codec").orEmpty()
        playback.subtitle = session.readText("sub-text").orEmpty()
        playback.hwdec = session.state.value.hwdec
        playback.gamma = session.state.value.transfer.orEmpty()
    } catch (failure: Throwable) {
        playback.error = failure.message ?: failure::class.simpleName.orEmpty()
    } finally {
        session.api.mpv_render_context_free(context)
        session.closeAfterRenderer()
        withTimeoutOrNull(5_000) { session.closed.await() }
    }
    return playback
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
    val report = System.getenv("VIPTV_MPV_SMOKE_REPORT")?.takeIf { it.isNotBlank() }?.let(Path::of)
    report?.let { Files.writeString(it, "") }
    val results = mutableListOf<SmokePlayback>()
    for (media in smokeMedia(System.getenv("VIPTV_MPV_SMOKE_MEDIA"))) {
        val started = System.nanoTime()
        val playback = playFixture(media)
        results += SmokePlayback(media, playback.frames, playback.picture, playback.error)
        val line = smokeReport(listOf(
            "media" to media, "width" to playback.width.toString(), "height" to playback.height.toString(),
            "frames" to playback.frames.toString(), "picture" to playback.picture.toString(),
            "hwdec" to playback.hwdec, "vcodec" to playback.videoCodec, "acodec" to playback.audioCodec,
            "sub" to playback.subtitle, "subcodec" to playback.subtitleCodec,
            "gamma" to playback.gamma, "error" to playback.error,
            "ms" to ((System.nanoTime() - started) / 1_000_000).toString(),
        ))
        report?.let { Files.writeString(it, line + "\n", StandardOpenOption.APPEND) }
    }
    val failures = smokeFailures(results)
    check(failures.isEmpty()) { "mpv smoke failed: " + failures.joinToString("; ") }
    Files.writeString(Path.of(requireNotNull(System.getenv("VIPTV_MPV_SMOKE_TEST"))), "verified-mpv-runtime")
}
