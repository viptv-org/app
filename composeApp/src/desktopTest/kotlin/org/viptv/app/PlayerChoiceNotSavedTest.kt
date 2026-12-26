package org.viptv.app

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.features.player.PlayerNoticeTag
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.player.PlaybackTrackKind
import org.viptv.app.state.FailureKind
import org.viptv.app.state.NoticeAction
import org.viptv.app.state.SETTINGS_CHANGED
import org.viptv.app.state.preferenceTarget
import org.viptv.app.state.rememberTrackChoice
import org.viptv.app.state.savePlaybackPreferences
import org.viptv.app.state.trackChoiceTarget
import org.viptv.app.state.PLAYER_SETTINGS_TARGET
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val WHAT = "Could not save this track choice to the profile."

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class PlayerChoiceNotSavedTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val layouts = settingsLayouts
    private val audio = trackChoiceTarget(PlaybackTrackKind.Audio)

    private fun app(surface: TestSurface = Surfaces.phone, player: Boolean = true, check: RetryApp.() -> Unit) =
        RetryApp(surface, images, density = if (System.getenv("VIPTV_RETRY_RENDERS") != null) surface.density else 1f, player = player).use {
            it.server.answers["PUT $PREFERENCES"] = PLAYER_PREFERENCES
            it.frames(10)
            it.check()
        }

    private fun RetryApp.pill() = lines().any { it.config.getOrNull(SemanticsProperties.TestTag) == PlayerNoticeTag }

    @Test @Each("layouts") fun aClosedPanelLeavesTheReasonToThePlayersNoticeForAMoment(surface: TestSurface) = app(surface) {
        openTracks()
        server.unreachable = { it.startsWith("PUT $PREFERENCES") }
        held {
            tap("Spanish")
            back()
            until("the closed panel") { control("Spanish") == null }
            frames(30)
        }
        val remote = focused()
        until("the answer") { state.mutations.failure(audio) != null }
        frames(10)
        assertTrue(pill() && says(WHAT), "nothing says why: ${labels()}")
        if (surface.television) assertEquals(remote, focused(), "the notice moved the remote")
        capture("the player's notice")
        openTracks()
        assertTrue(!pill() && says(WHAT), "the open panel says it on the row that was pressed: ${labels()}")
        frames(300)
        back()
        until("the closed panel") { control("Spanish") == null }
        frames(10)
        assertTrue(!pill() && !says(WHAT), "the notice stays: ${labels()}")
    }

    @Test fun aChoiceThatFailsAfterThePlayerClosedIsToldOnThePageWithRetry() = app(player = false) {
        server.unreachable = { it.startsWith("PUT $PREFERENCES") }
        controller.rememberTrackChoice(PlaybackTrackKind.Audio, "es")
        until("the reason") { says(WHAT) }
        assertEquals(NoticeAction.Retry, state.notice?.action)
        server.unreachable = { false }
        pressAgain()
        until("the saved choice") { state.mutations.entries.isEmpty() }
        frames(30)
        assertNull(state.notice)
    }

    @Test fun theReasonLeavesWithTheNextChoiceEvenWhenThatIsAlreadySaved() = app {
        server.refusing = { it.startsWith("PUT $PREFERENCES") }
        controller.rememberTrackChoice(PlaybackTrackKind.Audio, "es")
        controller.savePlaybackPreferences(state.preferences!!.preferences.copy(subtitle_font_scale = 1.5))
        clock.settle()
        assertEquals(FailureKind.Refused, state.mutations.failed(audio)?.kind)
        val saved = state.preferences!!.preferences
        controller.rememberTrackChoice(PlaybackTrackKind.Audio, saved.preferred_audio_language)
        assertNull(state.mutations.failed(audio), "the row of the saved language would say it was not saved")
        assertNotNull(state.mutations.failed(preferenceTarget(PLAYER_SETTINGS_TARGET)))
        controller.savePlaybackPreferences(saved)
        assertNull(state.mutations.failed(preferenceTarget(PLAYER_SETTINGS_TARGET)))
    }

    @Test fun aChoiceMadeWhileAnotherDeviceChangedTheSettingsIsLeftToTheViewer() = app {
        openTracks()
        server.answers["GET $PREFERENCES"] = """{"revision":2,"preferences":{"preferred_audio_language":"de"}}"""
        server.changedElsewhere = { it.startsWith("PUT $PREFERENCES") }
        tap("Spanish")
        until("the reason") { says(SETTINGS_CHANGED) }
        assertEquals("de", state.preferences?.preferences?.preferred_audio_language)
        assertEquals(1, server.asked.snapshot().count { it.startsWith("PUT $PREFERENCES") }, "the choice was sent again without a press")
        server.changedElsewhere = { false }
        pressAgain()
        until("the saved choice") { state.mutations.entries.isEmpty() }
        assertEquals(2, server.asked.snapshot().count { it.startsWith("PUT $PREFERENCES") })
    }
}
