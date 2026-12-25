package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.viptv.app.cast.CastArt
import org.viptv.app.cast.CastController
import org.viptv.app.cast.CastDevice
import org.viptv.app.cast.CastExpandedController
import org.viptv.app.cast.CastHost
import org.viptv.app.cast.CastPhase
import org.viptv.app.cast.CastSession
import org.viptv.app.cast.CastTarget
import org.viptv.app.components.ShowBackgrounds
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.downloads.DownloadSettings
import org.viptv.app.downloads.DownloadState
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.CalendarRow
import org.viptv.app.features.calendar.TvCalendarPreview
import org.viptv.app.features.calendar.TvCalendarRow
import org.viptv.app.features.details.DesktopEpisodeRow
import org.viptv.app.features.details.DetailEpisodeCard
import org.viptv.app.features.details.TvDetailBackdrop
import org.viptv.app.features.details.TvEpisodeCard
import org.viptv.app.features.downloads.DownloadRow
import org.viptv.app.features.history.HistoryRow
import org.viptv.app.features.history.TvHistoryScreen
import org.viptv.app.features.home.MISSING_ART_TAG
import org.viptv.app.features.home.MediaCard
import org.viptv.app.features.home.TvCatalogCard
import org.viptv.app.features.home.TvHomeBackdrop
import org.viptv.app.features.player.NextEpisodeCountdown
import org.viptv.app.features.player.PhoneNextEpisode
import org.viptv.app.features.player.StartupProgressScreen
import org.viptv.app.features.player.StillWatchingPrompt
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.StartupProgress
import org.viptv.app.state.StartupStage
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HistoryEntry
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
@TestTimeout(180)
class CardPictureSitesTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Site(val name: String, val width: Int, val height: Int, val television: Boolean, val posterFirst: Boolean = false,
        val pictures: Int = 1, val plate: ((Look, Card) -> Boolean)? = null, val draw: @Composable (Card) -> Unit)

    private class Seen(val background: Int, val poster: Int, val plate: Boolean)

    private class Host : CastHost {
        override val profileId = "1"
        override val server = null
        override val senderName = "Phone"
        override suspend fun admit(target: CastTarget, source: SourceCandidate, client: JsonObject, positionMillis: Long?, defaultReceiver: Boolean) = awaitCancellation()
        override suspend fun channelSource(target: CastTarget): SourceCandidate? = null
        override fun chooseSource(target: CastTarget) = Unit
        override fun playHere(target: CastTarget, positionMillis: Long?) = Unit
        override fun started(target: CastTarget) = Unit
        override fun refusal(error: Exception): String? = null
    }

    private fun history(card: Card) = HistoryDisplay(HistoryEntry(card, 1L), "Today")
    private fun calendar(card: Card) = CalendarEntry("1", "24", "20:00", card)
    private val filmTile: (Look, Card) -> Boolean = { look, _ -> MISSING_ART_TAG in look.tags }

    private val sites = listOf(
        Site("Continue Watching, TV", 460, 340, true, plate = { look, _ -> look.count(TvPlateFill) > SEEN }) { TvCatalogCard(it, 1f, false, focused = {}, open = {}) },
        Site("Continue Watching, phone and desktop", 320, 260, false, plate = filmTile) { MediaCard(it, width = 240, open = {}) },
        Site("Continue Watching backdrop, TV", 960, 540, true) { TvHomeBackdrop(it, browsing = true, hero = null) },
        Site("History, phone", 390, 160, false) { HistoryRow(history(it), true, {}, {}, true) },
        Site("History, desktop", 900, 160, false) { HistoryRow(history(it), false, {}, {}, true) },
        Site("History, TV", 960, 540, true) { TvHistoryScreen(listOf(history(it)), busy = false, error = null, open = {}, clear = {}) },
        Site("calendar row, phone", 390, 160, false, posterFirst = true) { CalendarRow(calendar(it), true, false, 1f, {}, {}) },
        Site("calendar row, desktop", 1000, 200, false, posterFirst = true) { CalendarRow(calendar(it), false, false, 1f, {}, {}) },
        Site("calendar row, TV", 1100, 200, true, posterFirst = true) {
            TvCalendarRow(calendar(it), 1f, false, null, null, remember { FocusRequester() }, {}, {})
        },
        Site("calendar preview, TV", 960, 540, true) {
            TvCalendarPreview(calendar(it), null, .5f, remember { FocusRequester() }, null, remember { FocusRequester() }, {}, {})
        },
        Site("Downloads", 390, 200, false) {
            DownloadRow(FakeDownloads.item(it, DownloadState.Completed), remember { FakeDownloads().actions() }, DownloadSettings(), FakeDownloads.NOW, {})
        },
        Site("episode list, TV", 520, 420, true, plate = { look, card -> card.title in look.texts }) {
            TvEpisodeCard(it, 1f, {}, {}, null, remember { FocusRequester() })
        },
        Site("episode list, phone", 390, 220, false) { DetailEpisodeCard(it, phone = true, play = {}) },
        Site("episode list, tablet", 420, 400, false) { DetailEpisodeCard(it, phone = false, play = {}) },
        Site("episode list, desktop", 900, 220, false) { DesktopEpisodeRow(it, play = {}) },
        Site("details backdrop, TV", 960, 540, true) { TvDetailBackdrop(it, .5f) { 0f } },
        Site("next episode, phone", 844, 390, false) {
            PhoneNextEpisode(it, {}, {}, WindowInsets(0), remember { NextEpisodeCountdown() }, reduceMotion = true)
        },
        Site("still watching", 844, 390, false) { StillWatchingPrompt("Harbour Lights", it, {}, {}, WindowInsets(0)) },
        Site("startup", 844, 390, false) {
            StartupProgressScreen(StartupProgress(StartupStage.Buffering, 1f, "Buffering"), it, reduceMotion = true, backdrop = true)
        },
        Site("cast bar", 120, 120, false, plate = { look, card -> card.title.take(1) in look.texts }) { CastArt(CastTarget(it), 64.dp, 8.dp) },
        Site("cast controller", 390, 844, false, pictures = 2) {
            val scope = rememberCoroutineScope()
            CastExpandedController(CastSession(CastDevice("Living Room TV"), CastTarget(it), CastPhase.Playing),
                remember { CastController(scope, Host()) }, {}, null)
        },
    )

    @Test fun aMissingStillShowsTheShowsBackgroundAndNeverThePlate() = everySite { site ->
        val card = episode()
        missing(still)
        if (site.posterFirst) missing(poster)
        ShowBackgrounds.learn(show.id, background)
        val shown = watch(site, card, "the show's background") { it.background > SEEN }
        assertTrue(shown.none { it.plate }, "a plate shows although a background is available")
        assertTrue(requests(still) in 1..site.pictures, "the still is asked once: ${requests(still)}")
        if (!site.posterFirst) assertEquals(0, requests(poster), "the background comes before the poster")

        val asked = requests(still)
        watch(site, card, "the background on the next visit") { it.background > SEEN }
        assertEquals(asked, requests(still), "a still that answered 404 is asked again on the next visit")
    }

    @Test fun withoutABackgroundTheMissingStillShowsThePosterAndNeverThePlate() = everySite { site ->
        val card = episode()
        missing(still, background)
        ShowBackgrounds.learn(show.id, background)
        val shown = watch(site, card, "the poster") { it.poster > SEEN }
        assertTrue(shown.none { it.plate }, "a plate shows although a poster is available")
        assertEquals(0, shown.last().background, "a background that is missing is not drawn")
    }

    @Test fun thePlateComesOnlyWhenNoPictureLoads() = everySite { site ->
        val card = episode()
        missing(still, background, poster)
        ShowBackgrounds.learn(show.id, background)
        val settled = watch(site, card, "the plate after every picture was tried") {
            requests(still) > 0 && requests(background) > 0 && requests(poster) > 0 && (it.plate || site.plate == null)
        }.last()
        assertEquals(0, settled.background + settled.poster, "nothing is left to draw")
    }

    private fun everySite(check: FakeCardArt.(Site) -> Unit) {
        val failures = sites.mapNotNull { site ->
            val art = FakeCardArt()
            runCatching { art.served { art.check(site) } }.exceptionOrNull()?.let { "${site.name}: ${it.message ?: it}" }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    private fun watch(site: Site, card: Card, what: String, reached: (Seen) -> Boolean): List<Seen> {
        val scene = uiScene(site.width, site.height) {
            ViptvTheme(site.television) { Box(Modifier.fillMaxSize().background(Palette.background)) { site.draw(card) } }
        }
        try {
            val frames = RecordedList<Seen>()
            var held = 0
            for (frame in 0L until FRAMES) {
                val look = scene.look(frame * FRAME_NANOS)
                frames += Seen(look.background, look.poster, site.plate?.invoke(look, card) == true)
                held = if (reached(frames.last())) held + 1 else 0
                if (held == HELD) return frames
            }
            throw AssertionError("$what never shows")
        } finally {
            scene.close()
        }
    }

    private companion object {
        const val TvPlateFill = 0xFF1A1A1C.toInt()
        const val SEEN = 800
        const val FRAMES = 180L
        const val HELD = 6
    }
}
