package org.viptv.app

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import org.viptv.app.state.*

internal enum class PipSide { Main, Small }

internal fun CoroutineScope.childScope() = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext.job))

@Stable
internal class DesktopPip(private val scope: CoroutineScope, first: ApplicationController, private val drawn: suspend (PipSide) -> Unit) {
    var main by mutableStateOf(first); private set
    var playing by mutableStateOf<ApplicationController?>(null); private set
    var leaveFullscreen: suspend () -> Unit = {}
    var bringMainForward: () -> Unit = {}
    var smallFocused: () -> Boolean = { false }
    private var moving: Job? = null
    private var watching: Job? = null

    val controllers: List<ApplicationController> get() = listOfNotNull(main, playing).distinct()

    fun open() {
        if (playing != null || moving?.isActive == true) return
        val player = main
        moving = scope.launch {
            leaveFullscreen()
            if (!player.plays()) return@launch
            playing = player
            settle(player, PipSide.Small)
            if (!player.plays()) { playing = null; return@launch }
            val browsing = player.beside(scope.childScope())
            main = browsing
            watch(player, browsing)
        }
    }

    fun openPlayer(forward: Boolean = true) {
        val (player, browsing) = apart() ?: return
        bringBack(player, browsing)
        if (forward) bringMainForward()
        moving = scope.launch {
            settle(player, PipSide.Main)
            playing = null
        }
    }

    fun backToShow() {
        val (player, browsing) = apart() ?: return
        bringBack(player, browsing)
        player.openDetailsFromPlayer()
        playing = null
        bringMainForward()
    }

    fun close() {
        val (player, browsing) = apart() ?: return
        watching?.cancel()
        val live = player.state.value.playback?.live == true
        player.endPlayback()
        end(player, browsing, live)
    }

    fun disconnect() = controllers.forEach { it.disconnect() }

    private fun apart(): Pair<ApplicationController, ApplicationController>? = playing?.takeIf { it !== main }?.let { it to main }

    private fun bringBack(player: ApplicationController, browsing: ApplicationController) {
        watching?.cancel()
        player.takeBack(browsing)
        main = player
        browsing.retire()
    }

    private fun end(player: ApplicationController, browsing: ApplicationController, live: Boolean) {
        val left = player.state.value
        playing = null
        if (left.screen == Screen.Connect) browsing.expireSession(browsing.connection, browsing.local)
        else {
            left.notice?.let { browsing.showNotice(it.text) }
            browsing.playbackEndedBeside(live)
        }
        player.retire()
    }

    private fun watch(player: ApplicationController, browsing: ApplicationController) {
        val live = player.state.value.playback?.live == true
        watching = scope.launch {
            launch { browsing.state.first { it.screen in ScreensWithoutPip }; player.endPlayback() }
            player.state.first { it.screen != Screen.Player }
            coroutineContext.cancelChildren()
            watching = null
            if (player.state.value.screen == Screen.Sources) {
                val forward = smallFocused()
                bringBack(player, browsing)
                playing = null
                if (forward) bringMainForward()
            } else end(player, browsing, live)
        }
    }

    private suspend fun settle(player: ApplicationController, side: PipSide) = coroutineScope {
        val left = launch { player.state.first { it.screen != Screen.Player } }
        val shown = launch { drawn(side) }
        select { left.onJoin {}; shown.onJoin {} }
        coroutineContext.cancelChildren()
    }

    private fun ApplicationController.plays() = state.value.screen == Screen.Player

    private companion object {
        val ScreensWithoutPip = setOf(Screen.Player, Screen.Connect, Screen.Profiles, Screen.ProfilePin)
    }
}
