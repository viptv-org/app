package org.viptv.app

import androidx.compose.ui.input.key.Key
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
    private val setting = preferenceTarget(PLAYER_SETTINGS_TARGET)
    private val lists = listOf("every setting", "Size", "Background")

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
        assertNotNull(state.mutations.failed(setting))
        controller.savePlaybackPreferences(saved)
        assertNull(state.mutations.failed(setting))
    }

    private fun RetryApp.failASettingAndPlayTheNextFilm() {
        openTracks()
        tap("Size")
        tap("Large")
        until("the failed setting") { state.mutations.failure(setting) != null }
        play(1)
        until("the closed panel") { control("Spanish") == null }
        openTracks()
    }

    private fun RetryApp.open(list: String): String {
        val first = when (list) { "Size" -> "Small"; "Background" -> "None"; else -> "Size" }
        if (first != "Size") tap(list)
        until(first) { control(first) != null }
        frames(30)
        return first
    }

    private fun RetryApp.reasonStandsAbove(row: String) {
        val below = checkNotNull(control(row)).boundsInRoot
        val reason = lines().filter { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { state.mutations.failure(setting)!! in it.text } }
        assertTrue(reason.any { it.boundsInRoot.height >= it.size.height - 1 && it.boundsInRoot.top > 0 && it.boundsInRoot.bottom <= below.top },
            "the reason is not above $row at $below: ${reason.map { it.boundsInRoot }}, ${labels()}")
    }

    @Test @Each("lists") fun aSettingThatFailedInTheLastPlaybackIsRepeatedFromAnyListOfThisOne(list: String) = app(Surfaces.tv) {
        server.unreachable = { it.startsWith("PUT $PREFERENCES") }
        failASettingAndPlayTheNextFilm()
        val first = open(list)
        reasonStandsAbove(first)
        capture("earlier-setting-$list-no-answer")
        reach(first)
        key(Key.DirectionUp)
        frames(4)
        assertTrue(focused().singleOrNull().orEmpty().startsWith("Retry"), "Up from $first leads to ${focused()}")
        server.unreachable = { false }
        key(Key.Enter)
        until("the saved setting") { state.mutations.entries.isEmpty() }
        frames(30)
        assertNull(control("Retry"), "Retry stays after the setting was saved")
        assertEquals(true, control(first)?.config?.getOrNull(SemanticsProperties.Focused), "Retry left the remote on ${focused()}")
    }

    @Test @Each("lists") fun aSettingThatWasRefusedInTheLastPlaybackSaysWhyInAnyListOfThisOne(list: String) = app(Surfaces.tv) {
        server.refusing = { it.startsWith("PUT $PREFERENCES") }
        failASettingAndPlayTheNextFilm()
        reasonStandsAbove(open(list))
        assertNull(control("Retry"), "a refusal offers Retry")
        capture("earlier-setting-$list-refused")
    }

    @Test fun aSettingThatFailsBehindAnotherOpenOneIsNamedAboveIt() = app(Surfaces.tv) {
        openTracks()
        server.unreachable = { it.startsWith("PUT $PREFERENCES") }
        held {
            tap("Size")
            tap("Large")
            back()
            open("Background")
        }
        val remote = focused()
        until("the failed setting") { state.mutations.failure(setting) != null }
        frames(30)
        assertEquals(remote, focused(), "the reason moved the remote")
        reasonStandsAbove("None")
        assertTrue(lines().any { label(it) == "Size" }, "nothing says which setting it was: ${labels()}")
        capture("setting-behind-another")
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
