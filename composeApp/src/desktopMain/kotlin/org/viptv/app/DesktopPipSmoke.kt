package org.viptv.app

import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.awt.Window
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.features.player.LocalDesktopPlayerKeyHost
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.mpv.MpvSession
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.endPlayback
import org.viptv.app.updates.AppWithUpdates
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity

private const val CLOSED_MILLIS = 5_000L

private suspend fun openConnections(uri: String): Int? = if (!uri.startsWith("http")) null else withContext(Dispatchers.IO) {
    val server = URI(uri)
    Socket(server.host, server.port).use { socket ->
        socket.getOutputStream().write("GET /connections HTTP/1.0\r\n\r\n".encodeToByteArray())
        socket.getInputStream().readBytes().decodeToString().substringAfterLast("\r\n").trim().toInt()
    }
}

private class DrawnFrame(val window: Window?, val frame: Long, val atNanos: Long)

internal fun verifyPackagedPictureInPicture(uri: String) {
    val report = System.getenv("VIPTV_PIP_SMOKE_REPORT")?.let(Path::of)
    val hands = System.getenv("VIPTV_PIP_SMOKE_HANDS_SECONDS")?.toLongOrNull() ?: 0
    val lines = mutableListOf<String>()
    fun tell(line: String) { lines += line; println(line); report?.let { Files.write(it, lines) } }
    var failure: Throwable? = null
    application(exitProcessOnExit = false) {
        val scope = rememberCoroutineScope()
        val desktop = remember {
            DesktopPictureInPicture(scope, ApplicationController(scope.childScope()).also {
                it.mutable.value = ApplicationState(screen = Screen.Library, selectedProfile = "fixture", localMode = true)
            })
        }
        val pip = desktop.pip
        val drawn = remember { CopyOnWriteArrayList<DrawnFrame>() }
        desktop.stage?.drawn = { window, frame, atNanos -> drawn += DrawnFrame(window, frame, atNanos) }
        desktop.SmallWindow()
        DesktopAppWindow(::exitApplication, "VIPTV", rememberWindowState(position = WindowPosition(20.dp, 20.dp), width = 1000.dp, height = 640.dp), framed = !desktopIsMac()) {
            val controls = DesktopWindowControls(minimize = {}, maximize = {}, close = ::exitApplication)
            SideEffect { pip.bringMainForward = { bringWindowToFront(window) } }
            CompositionLocalProvider(LocalDesktopPlayerKeyHost provides desktop.mainKeys) {
                desktop.InMainWindow(window) {
                    AppWithUpdates(null, television = false, promptAllowed = false) {
                        DesktopShell(pip.main, remember(pip.main) { GlobalBack(pip.main) }, desktopIsMac(), controls, manageControllerLifecycle = false,
                            openPictureInPicture = desktop.open)
                    }
                }
            }
            LaunchedEffect(Unit) {
                suspend fun handOver(name: String, move: () -> Unit, done: () -> Boolean) {
                    drawn.clear()
                    delay(1_000)
                    val asked = System.nanoTime()
                    move()
                    withTimeout(10_000) { snapshotFlow(done).first { it } }
                    delay(1_000)
                    val frames = drawn.distinctBy { it.frame }.zipWithNext { one, two -> (two.atNanos - one.atNanos) / 1_000_000 }
                    val first = drawn.filter { it.atNanos >= asked }.groupBy { it.window }.minByOrNull { (window, _) -> if (window === drawn.first().window) Long.MAX_VALUE else 0 }
                    tell("hand-over=$name asked=${java.time.LocalTime.now().minusNanos(System.nanoTime() - asked)} frames=${frames.size} draws=${drawn.size} largest_gap_ms=${frames.maxOrNull()} usual_gap_ms=${frames.sorted().getOrNull(frames.size / 2)} " +
                        "first_ms=${first?.value?.minOf { it.atNanos }?.let { (it - asked) / 1_000_000 }} " +
                        "long_gaps=${drawn.distinctBy { it.frame }.zipWithNext().filter { (one, two) -> two.atNanos - one.atNanos > 50_000_000 }.joinToString { (one, two) -> "${(one.atNanos - asked) / 1_000_000}+${(two.atNanos - one.atNanos) / 1_000_000}" }} windows=${drawn.map { it.window }.distinct().size}")
                }
                try {
                    val stage = checkNotNull(desktop.stage)
                    fun start(title: String) {
                        val player = pip.main
                        player.firstFrameSeen = false
                        player.mutable.value = player.state.value.copy(screen = Screen.Player, playerReturn = Screen.Library, playback = PlaybackInput(title, uri), presentation = null,
                            sourceTitle = Card(MediaIdentity(title, "movie", emptyList()), provider_id = "fixture", title = title, badges = emptyList()))
                    }
                    suspend fun presented(): MpvSession {
                        withTimeout(20_000) { pip.main.state.first { it.presentation != null } }
                        return checkNotNull(stage.latest).session
                    }
                    suspend fun play(title: String): MpvSession { start(title); return presented() }
                    suspend fun openSmall() {
                        checkNotNull(desktop.open)()
                        withTimeout(10_000) { snapshotFlow { pip.playing != null && pip.main !== pip.playing }.first { it } }
                        delay(1_000)
                    }
                    suspend fun ends(how: String, session: MpvSession, others: Int = 0, end: () -> Unit) {
                        val asked = System.nanoTime()
                        end()
                        fun millis() = (System.nanoTime() - asked) / 1_000_000
                        checkNotNull(withTimeoutOrNull(CLOSED_MILLIS) { session.closed.await() }) { "$how: mpv still runs after $CLOSED_MILLIS ms" }
                        val closed = millis()
                        while (openConnections(uri).let { it != null && it != others }) {
                            check(millis() < CLOSED_MILLIS) { "$how: ${openConnections(uri)} connections to the video are open, expected $others" }
                            delay(50)
                        }
                        tell("ended=$how mpv_closed_ms=$closed connection_gone_ms=${millis()}")
                    }
                    delay(1_500)
                    val first = play("Fixture")
                    val player = pip.main
                    delay(1_500)
                    repeat(2) { turn ->
                        handOver("open-${turn + 1}", { desktop.open?.invoke() }) { pip.playing != null && pip.main !== pip.playing }
                        val small = checkNotNull(desktop.smallWindow)
                        check(pip.main.state.value.screen == Screen.Library) { "the main window shows ${pip.main.state.value.screen}" }
                        tell("small=${small.place()} on_top=${small.isAlwaysOnTop} title=${(small as java.awt.Frame).title}")
                        if (turn == 0 && hands > 0) {
                            tell("hands")
                            var last = small.place()
                            repeat((hands * 20).toInt()) {
                                delay(50)
                                if (small.place() != last) { last = small.place(); tell("small=$last") }
                            }
                        }
                        handOver("return-${turn + 1}", { pip.openPlayer() }) { pip.playing == null }
                        check(pip.main === player && player.state.value.screen == Screen.Player)
                    }
                    ends("main", first) { player.endPlayback() }
                    val second = play("Closed in the small window")
                    openSmall()
                    ends("small", second) { pip.close() }
                    check(pip.playing == null && pip.main.state.value.screen == Screen.Library)
                    val third = play("Replaced")
                    openSmall()
                    ends("replaced", third, others = 1) { start("Another title") }
                    val fourth = presented()
                    check(pip.playing == null && !fourth.closed.isCompleted)
                    check(openConnections(uri).let { it == null || it == 1 }) { "the replaced video is still connected" }
                    ends("main-again", fourth) { pip.main.endPlayback() }
                    tell("passed")
                } catch (error: Throwable) { failure = error; tell("failed=$error") }
                finally { exitApplication() }
            }
        }
    }
    failure?.printStackTrace()
    exitProcess(if (failure == null) 0 else 1)
}
