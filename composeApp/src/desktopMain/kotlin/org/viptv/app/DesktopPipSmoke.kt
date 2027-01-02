package org.viptv.app

import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.awt.Window
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.system.exitProcess
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.features.player.LocalDesktopPlayerKeyHost
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.mpv.MpvSession
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.updates.AppWithUpdates
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity

private class DrawnFrame(val window: Window?, val frame: Long, val atNanos: Long)

internal fun verifyPackagedPictureInPicture(uri: String) {
    val report = System.getenv("VIPTV_PIP_SMOKE_REPORT")?.let(Path::of)
    val hands = System.getenv("VIPTV_PIP_SMOKE_HANDS_SECONDS")?.toLongOrNull() ?: 0
    val lines = mutableListOf<String>()
    fun tell(line: String) { lines += line; println(line); report?.let { Files.write(it, lines) } }
    var failure: Throwable? = null
    val sessions = mutableSetOf<MpvSession>()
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
                    val player = pip.main
                    delay(1_500)
                    player.mutable.value = player.state.value.copy(screen = Screen.Player, playerReturn = Screen.Library, playback = PlaybackInput("fixture", uri),
                        sourceTitle = Card(MediaIdentity("fixture", "movie", emptyList()), provider_id = "fixture", title = "Fixture", badges = emptyList()))
                    withTimeout(20_000) { player.state.first { it.presentation != null } }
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
                    tell("passed")
                } catch (error: Throwable) { failure = error; tell("failed=$error") }
                finally { desktop.stage?.playbacks?.mapTo(sessions) { it.session }; exitApplication() }
            }
        }
    }
    failure?.printStackTrace()
    runBlocking { withTimeoutOrNull(5_000) { sessions.forEach { it.closed.await() } } }
    exitProcess(if (failure == null) 0 else 1)
}
