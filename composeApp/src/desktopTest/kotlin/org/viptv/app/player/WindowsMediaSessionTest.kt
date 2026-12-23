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

    private val calls = RecordedList<String>()
    private val callbacks = DesktopMediaCallbacks(
        play = { calls += "play" }, pause = { calls += "pause" }, seekTo = { calls += "seek $it" },
        next = { calls += "next" }, previous = { calls += "previous" })
    private val artwork = "https://media.example/poster.webp?token=secret"

    private fun episode(paused: Boolean = false) =
        mediaState("Pilot – “één”", "Example Show", "S1 E1", next = true, paused = paused, artwork = artwork)

    private fun withPlayer(state: MediaSessionState, test: suspend (SystemClient, SystemMediaSession) -> Unit): Unit = runBlocking {
        assumeTrue("needs a Windows desktop", Platform.isWindows() && System.getenv("VIPTV_DESKTOP_WINDOW_TEST") == "1")
        lateinit var window: ComposeWindow
        SwingUtilities.invokeAndWait { window = ComposeWindow().apply { title = "VIPTV"; setSize(400, 300); isVisible = true } }
        val script = Files.createTempFile("viptv-media-client-", ".ps1")
        javaClass.getResourceAsStream("/windows-media-client.ps1")!!.use { Files.copy(it, script, StandardCopyOption.REPLACE_EXISTING) }
        val session = SystemMediaSession { SmtcControls(it, window.windowHandle) }
        try {
            SystemClient(script).use { client ->
                session.update(state, callbacks)
                awaitState(20.seconds, "the media service") { session.available.value }
                client.awaitAnswer("show", "the player") { it.startsWith(state.metadata.title) }
                test(client, session)
                session.release()
                client.awaitAnswer("show", "an empty media flyout") { it == "none" }
            }
            Unit
        } finally {
            session.release()
            SwingUtilities.invokeAndWait { window.dispose() }
            Files.deleteIfExists(script)
        }
    }

    private suspend fun reaches(expected: String, action: () -> Unit) {
        calls.clear()
        action()
        awaitState(what = "$expected to reach the player") { calls.snapshot() == listOf(expected) }
    }

    @Test @TestTimeout(120) fun windowsShowsTheEpisodeAndItsArtwork() = withPlayer(episode()) { client, session ->
        client.awaitAnswer("show", "the episode without artwork") {
            it == "Pilot – “één”|Example Show · S1 E1|Playing|Video|Pause,Next,FastForward,Rewind,PlaybackPosition|30|120|120|"
        }
        session.setArtwork(MediaSessionArtwork(artwork, "512x768"), pngImage(20, 30))
        val picture = Base64.getEncoder().encodeToString(mediaArtworkPng(pngImage(20, 30)))
        client.awaitAnswer("show", "the artwork") { it.endsWith("|120|120|$picture") }
        session.update(episode(paused = true), callbacks)
        client.awaitAnswer("show", "the paused episode") { "|Paused|Video|Play,Next," in it }
    }

    @Test @TestTimeout(120) fun theMediaFlyoutControlsThePlayer() = withPlayer(episode()) { client, session ->
        suspend fun press(command: String, expected: String) = reaches(expected) { assertEquals("True", client.ask(command)) }
        press("TryPauseAsync", "pause")
        press("TrySkipNextAsync", "next")
        press("TryFastForwardAsync", "seek 40000")
        press("TryRewindAsync", "seek 20000")
        press("TryChangePlaybackPositionAsync 610000000", "seek 61000")
        session.update(episode(paused = true), callbacks)
        client.awaitAnswer("show", "the paused episode") { "|Paused|" in it }
        press("TryPlayAsync", "play")
    }

    @Test @TestTimeout(120) fun theKeyboardsMediaKeysControlThePlayer() = withPlayer(episode()) { client, session ->
        fun press(key: Int) {
            Keyboard.api.keybd_event(key.toByte(), 0, 0, 0)
            Keyboard.api.keybd_event(key.toByte(), 0, 2, 0)
        }
        reaches("pause") { press(0xB3) }
        reaches("next") { press(0xB0) }
        session.update(episode(paused = true), callbacks)
        client.awaitAnswer("show", "the paused episode") { "|Paused|" in it }
        reaches("play") { press(0xB3) }
    }

    @Test @TestTimeout(120) fun aLiveChannelHasNoTimeline() =
        withPlayer(mediaState("Channel 1", artist = "The News", live = true, previous = true)) { client, session ->
            val channel = "Channel 1|The News|Playing|Video|Pause,Previous|0|0|0|"
            client.awaitAnswer("show", "the channel") { it == channel }
            session.update(episode(), callbacks)
            client.awaitAnswer("show", "the episode") { it.startsWith("Pilot") && ",PlaybackPosition|30|120|120|" in it }
            session.update(mediaState("Channel 1", artist = "The News", live = true, previous = true), callbacks)
            client.awaitAnswer("show", "the channel again") { it == channel }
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
