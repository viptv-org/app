package org.viptv.app.player

import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.viptv.app.RecordedList
import org.viptv.app.awaitState
import org.viptv.app.guardrails.TestTimeout
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Base64
import javax.swing.SwingUtilities
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

private interface Keyboard : Library {
    fun keybd_event(key: Byte, scan: Byte, flags: Int, extra: Long)

    companion object {
        val api: Keyboard by lazy { Native.load("user32", Keyboard::class.java) }
    }
}

class WindowsMediaSessionTest {
    private class SystemClient(script: Path) : AutoCloseable {
        private val process = ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script.toString())
            .redirectErrorStream(true).start()
        private val input = process.outputWriter()
        private val output = process.inputReader(Charsets.UTF_8)

        init {
            val first = output.readLine()
            check(first == "ready") { "$first ${output.readText()}" }
        }

        fun ask(command: String): String {
            input.write(command); input.newLine(); input.flush()
            return checkNotNull(output.readLine()) { "The client stopped at $command" }
        }

        suspend fun awaitAnswer(command: String, what: String, expected: (String) -> Boolean): String {
            var answer = ""
            try {
                awaitState(20.seconds, what) { ask(command).also { answer = it }.let(expected) }
            } catch (failure: AssertionError) {
                throw AssertionError("${failure.message}; last answer: $answer", failure)
            }
            return answer
        }

        override fun close() { process.destroyForcibly().waitFor() }
    }

    @Test @TestTimeout(180) fun windowsShowsAndControlsThePlayer() = runBlocking {
        assumeTrue("needs a Windows desktop", Platform.isWindows() && System.getenv("VIPTV_DESKTOP_WINDOW_TEST") == "1")
        lateinit var window: ComposeWindow
        SwingUtilities.invokeAndWait { window = ComposeWindow().apply { title = "VIPTV"; setSize(400, 300); isVisible = true } }
        val script = Files.createTempFile("viptv-media-client-", ".ps1")
        javaClass.getResourceAsStream("/windows-media-client.ps1")!!.use { Files.copy(it, script, StandardCopyOption.REPLACE_EXISTING) }
        val calls = RecordedList<String>()
        val callbacks = DesktopMediaCallbacks(
            play = { calls += "play" }, pause = { calls += "pause" }, seekTo = { calls += "seek $it" },
            next = { calls += "next" }, previous = { calls += "previous" })
        val session = SystemMediaSession { SmtcControls(it, window.windowHandle) }
        try {
            SystemClient(script).use { client ->
                val artwork = "https://media.example/poster.webp?token=secret"
                val episode = mediaState("Pilot – “één”", "Example Show", "S1 E1", next = true, artwork = artwork)
                session.update(episode, callbacks)
                awaitState(20.seconds, "the media service") { session.available.value }
                session.setArtwork(episode.metadata.artwork.single(), pngImage(20, 30))

                val picture = Base64.getEncoder().encodeToString(mediaArtworkPng(pngImage(20, 30)))
                client.awaitAnswer("show", "the episode with its artwork") {
                    it == "Pilot – “één”|Example Show · S1 E1|Playing|Video|Pause,Next,FastForward,Rewind,PlaybackPosition|30|120|120|$picture"
                }

                suspend fun press(command: String, expected: String) {
                    calls.clear()
                    assertEquals("True", client.ask(command))
                    awaitState(what = "$command to reach the player") { calls.snapshot() == listOf(expected) }
                }
                suspend fun pressKey(key: Int, expected: String) {
                    calls.clear()
                    Keyboard.api.keybd_event(key.toByte(), 0, 0, 0)
                    Keyboard.api.keybd_event(key.toByte(), 0, 2, 0)
                    awaitState(what = "key $key to reach the player") { calls.snapshot() == listOf(expected) }
                }
                press("TryPauseAsync", "pause")
                press("TrySkipNextAsync", "next")
                press("TryFastForwardAsync", "seek 40000")
                press("TryRewindAsync", "seek 20000")
                press("TryChangePlaybackPositionAsync 610000000", "seek 61000")

                pressKey(0xB3, "pause")
                pressKey(0xB0, "next")

                session.update(mediaState("Pilot – “één”", "Example Show", "S1 E1", next = true, paused = true, artwork = artwork), callbacks)
                client.awaitAnswer("show", "the paused episode") { "|Paused|" in it }
                press("TryPlayAsync", "play")
                pressKey(0xB3, "play")

                session.update(mediaState("Channel 1", live = true, previous = true), callbacks)
                client.awaitAnswer("show", "the channel without seeking or artwork") {
                    it.startsWith("Channel 1||Playing|Video|") && it.endsWith("|0|0|0|") && "FastForward" !in it && "Next" !in it && "Previous" in it
                }

                session.release()
                client.awaitAnswer("show", "an empty media flyout") { it == "none" }
                Unit
            }
        } finally {
            session.release()
            SwingUtilities.invokeAndWait { window.dispose() }
            Files.deleteIfExists(script)
        }
    }

    @Test fun aWindowThatDoesNotExistLeavesPlaybackAlone() = runBlocking {
        assumeTrue("needs Windows", Platform.isWindows())
        val lost = RecordedList<Unit>()
        SmtcControls(object : SystemMediaListener {
            override fun opened() = Unit
            override fun lost() { lost += Unit }
            override fun command(command: DesktopMediaCommand, positionMillis: Long?) = Unit
            override fun seekBy(offsetMillis: Long) = Unit
        }, 0)
        awaitState(20.seconds, "the service to give up") { lost.size == 1 }
    }
}
