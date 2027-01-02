package org.viptv.app

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.viptv.app.state.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopPipTest : PlaybackBesideFixture() {
    private val asksForPicture = mutableListOf<PipSide>()
    private val steps = mutableListOf<String>()
    private var drawn = CompletableDeferred<Unit>()
    private var focused = false

    private fun TestScope.pip(player: ApplicationController) = DesktopPip(scopeOfItsOwn(), player) { side -> asksForPicture += side; drawn.await() }.also {
        it.leaveFullscreen = { steps += "left fullscreen" }
        it.bringMainForward = { steps += "main forward" }
        it.smallFocused = { focused }
    }

    private fun TestScope.opened(player: ApplicationController) = pip(player).also {
        drawn.complete(Unit)
        it.open(); runCurrent()
        assertSame(player, it.playing)
        assertNotSame(player, it.main)
        steps.clear(); asked.clear()
    }

    private fun DesktopPip.ended() { assertNull(playing); assertEquals(1, controllers.size) }

    @Test fun theMainWindowKeepsThePlayerUntilTheSmallOneHasDrawn() = runTest {
        val player = playing()
        val pip = pip(player)
        pip.open(); pip.open(); runCurrent()
        assertEquals(listOf("left fullscreen"), steps)
        assertEquals(listOf(PipSide.Small), asksForPicture)
        assertSame(player, pip.playing)
        assertSame(player, pip.main)
        drawn.complete(Unit); runCurrent()
        assertSame(player, pip.playing)
        assertEquals(Screen.Library, pip.main.state.value.screen)
        assertEquals(setOf(player, pip.main), pip.controllers.toSet())
        assertEquals(1, asked.count { it == "POST /api/playback" })
        player.closePlayer()
    }

    @Test fun thePlayerKnowsOfAPauseBeforeAnyWindowHasDrawnIt() = runTest {
        val player = playing()
        val input = assertNotNull(player.state.value.playback)
        val stage = assertNotNull(DesktopPictureInPicture(scopeOfItsOwn(), player).stage)
        assertEquals(false, stage.wantsPause(input))
        player.pausePlayback()
        assertEquals(true, stage.wantsPause(input))
        player.closePlayer()
        assertNull(stage.wantsPause(input))
    }

    @Test fun theSmallWindowKeepsPlayingUntilTheMainOneHasDrawn() = runTest {
        val player = playing()
        val input = player.state.value.playback
        val pip = opened(player)
        drawn = CompletableDeferred()
        pip.openPlayer(); runCurrent()
        assertSame(player, pip.main)
        assertSame(player, pip.playing)
        assertEquals(PipSide.Main, asksForPicture.last())
        assertEquals(listOf("main forward"), steps)
        drawn.complete(Unit); runCurrent()
        pip.ended()
        assertSame(input, player.state.value.playback)
        assertEquals(Screen.Player, player.state.value.screen)
        assertEquals(emptyList(), writes())
        player.closePlayer()
    }

    @Test fun aPlayerClosedBeforeTheSmallWindowHasDrawnEndsIt() = runTest {
        val player = playing()
        val pip = pip(player)
        pip.open(); runCurrent()
        player.closePlayer(); runCurrent()
        pip.ended()
        assertSame(player, pip.main)
        assertEquals(Screen.Sources, player.state.value.screen)
    }

    @Test fun closingSavesThePlaceAndLeavesTheMainWindowWhereItIs() = runTest {
        val player = playing()
        val pip = opened(player)
        val browsing = pip.main
        browsing.navigate(Screen.Settings); runCurrent(); asked.clear()
        pip.close(); pip.close(); runCurrent()
        pip.ended()
        assertSame(browsing, pip.main)
        assertEquals(Screen.Settings, browsing.state.value.screen)
        assertEquals(listOf("PUT /api/profiles/profile/progress", "DELETE /api/playback/lease-1"), writes())
        assertEquals(emptyList(), steps)
        assertFalse(player.scope.isActive)
    }

    @Test fun backToTheShowOpensItInTheMainWindow() = runTest {
        val player = playing()
        val pip = opened(player)
        pip.backToShow(); runCurrent()
        pip.ended()
        assertSame(player, pip.main)
        assertEquals(Screen.Details, player.state.value.screen)
        assertNull(player.state.value.playback)
        assertEquals(listOf("main forward"), steps)
    }

    @Test fun theSourcePickerOpensInTheMainWindowAndTakesFocusOnlyFromTheSmallOne() = runTest {
        for (watching in listOf(false, true)) {
            val player = playing()
            val pip = opened(player)
            focused = watching
            player.closePlayer(); runCurrent()
            pip.ended()
            assertSame(player, pip.main)
            assertEquals(Screen.Sources, pip.main.state.value.screen)
            assertEquals(if (watching) listOf("main forward") else emptyList(), steps)
        }
    }

    @Test fun anotherTitleInTheMainWindowEndsTheSmallOne() = runTest {
        val player = playing()
        val pip = opened(player)
        val browsing = pip.main
        browsing.updateState { it.copy(screen = Screen.Sources, sourceTitle = other, sources = listOf(otherSource)) }
        browsing.playSource(otherSource); runCurrent()
        pip.ended()
        assertSame(browsing, pip.main)
        assertEquals(Screen.Player, browsing.state.value.screen)
        assertEquals("PUT /api/profiles/profile/progress", writes().first())
        browsing.closePlayer()
    }

    @Test fun theSmallWindowNeverStaysOverTheProfilePicker() = runTest {
        for (screen in listOf(Screen.Profiles, Screen.ProfilePin, Screen.Connect)) {
            val player = playing()
            val pip = opened(player)
            val browsing = pip.main
            browsing.updateState { it.copy(screen = screen) }; runCurrent()
            pip.ended()
            assertSame(browsing, pip.main)
            assertEquals(screen, browsing.state.value.screen)
            assertEquals("PUT /api/profiles/profile/progress", writes().first())
        }
    }

    @Test fun aSessionThatExpiresInTheSmallWindowSignsTheMainOneOut() = runTest {
        val player = playing()
        val pip = opened(player)
        val browsing = pip.main
        player.expireSession(player.connection, player.local); runCurrent()
        pip.ended()
        assertSame(browsing, pip.main)
        assertEquals(Screen.Connect, browsing.state.value.screen)
    }
}
