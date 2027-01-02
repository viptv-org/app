package org.viptv.app

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackBesideTest : PlaybackBesideFixture() {
    private fun TestScope.beside(playing: ApplicationController) = playing.beside(scopeOfItsOwn())

    @Test fun theMainWindowGoesWhereBackLeadsPastTheSourcePickerWhileThePlaybackStays() = runTest {
        val playing = playing()
        val before = playing.state.value
        val browsing = beside(playing)
        assertEquals(Screen.Library, browsing.state.value.screen)
        assertNull(browsing.state.value.playback)
        assertSame(playing.connection, browsing.connection)
        assertEquals("profile", browsing.state.value.selectedProfile)
        assertSame(before, playing.state.value)
        browsing.navigate(Screen.Settings); runCurrent()
        assertEquals(Screen.Settings, browsing.state.value.screen)
        assertSame(before.playback, playing.state.value.playback)
        assertEquals(1, asked.count { it == "POST /api/playback" })
        playing.closePlayer()
    }

    @Test fun comingBackKeepsThePlaybackAndBackLeadsWhereItLedBefore() = runTest {
        val playing = playing()
        val input = playing.state.value.playback
        val browsing = beside(playing)
        browsing.updateState { it.copy(screen = Screen.Search, library = listOf(other)) }
        playing.takeBack(browsing); browsing.retire(); runCurrent()
        assertSame(input, playing.state.value.playback)
        assertEquals(Screen.Player, playing.state.value.screen)
        assertEquals(listOf(other), playing.state.value.library)
        assertEquals(1, asked.count { it == "POST /api/playback" })
        assertFalse(browsing.scope.isActive)
        assertTrue(playing.scope.isActive)
        playing.closePlayer()
        assertEquals(Screen.Sources, playing.state.value.screen)
    }

    @Test fun closingSavesThePlaceReleasesTheStreamAndLeavesTheMainWindowAlone() = runTest {
        val playing = playing()
        val browsing = beside(playing)
        asked.clear()
        val shown = browsing.state.value.screen
        playing.endPlayback()
        assertNotEquals(Screen.Player, playing.state.value.screen)
        assertNull(playing.state.value.playback)
        runCurrent()
        assertEquals(listOf("PUT /api/profiles/profile/progress", "DELETE /api/playback/lease-1"), writes())
        assertEquals(shown, browsing.state.value.screen)
        playing.retire(); runCurrent()
        assertFalse(playing.scope.isActive)
        assertTrue(browsing.scope.isActive)
    }

    @Test fun anotherTitleInTheMainWindowSavesTheOldPlaceBeforeItOpens() = runTest {
        val playing = playing()
        val browsing = beside(playing)
        asked.clear()
        browsing.updateState { it.copy(screen = Screen.Sources, sourceTitle = other, sources = listOf(otherSource)) }
        browsing.playSource(otherSource); runCurrent()
        assertEquals(listOf("PUT /api/profiles/profile/progress", "DELETE /api/playback/lease-1", "POST /api/playback"), writes())
        assertNull(playing.state.value.playback)
        assertEquals("lease-1", browsing.state.value.playback?.id)
        browsing.closePlayer()
    }

    @Test fun signingOutSavesThePlaceWhileTheSessionStillWorks() = runTest {
        val playing = playing()
        val browsing = beside(playing)
        asked.clear()
        browsing.signOut(); runCurrent(); advanceTimeBy(20_000); runCurrent()
        assertNull(playing.state.value.playback)
        val sent = asked.toList()
        val saved = sent.indexOf("PUT /api/profiles/profile/progress")
        assertTrue(saved >= 0, sent.toString())
        assertTrue(sent.indexOf("DELETE /api/playback/lease-1") > saved, sent.toString())
        assertTrue(sent.drop(saved + 1).any { "logout" in it || "session" in it }, sent.toString())
    }

    @Test fun anExpiredSessionEndsThePlaybackBesideIt() = runTest {
        val playing = playing()
        val browsing = beside(playing)
        unauthorized = true
        browsing.expireSession(browsing.connection, browsing.local); runCurrent()
        assertNull(playing.state.value.playback)
        assertNotEquals(Screen.Player, playing.state.value.screen)
    }

    @Test fun aSavedPlaceShowsOnTheMainWindowsPage() = runTest {
        val playing = playing()
        val browsing = beside(playing)
        browsing.updateState { it.copy(screen = Screen.Details, detail = DetailSnapshot(title, episodes = emptyList())) }
        playing.reflectSavedProgress(title, 900_000, 1_400_000, completed = false)
        assertNotEquals(title, browsing.state.value.detail?.item)
        playing.closePlayer()
    }
}
