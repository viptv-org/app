package org.viptv.app

import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.features.history.captionLines
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.HistoryEntry
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertEquals

class HistoryDescriptorTest {
    private fun lines(title: String, episodeTitle: String?, episode: EpisodeCoordinates?) = HistoryDisplay(
        HistoryEntry(Card(MediaIdentity("tt570:1:7", "series", emptyList(), episode), provider_id = "addon:21", title = title, badges = emptyList()),
            1L, completed_at_millis = 1L, episode_title = episodeTitle), "Today").captionLines()

    @Test fun anEpisodesNameStandsUnderItsShowWithTheStateBelow() {
        assertEquals(listOf("S2 E7 · Low Tide", "Watched"), lines("Paper Lanterns", "Low Tide", EpisodeCoordinates("aired", 2, 7)))
        assertEquals(listOf("E7 · Low Tide", "Watched"), lines("Paper Lanterns", "Low Tide", EpisodeCoordinates("aired", null, 7)))
    }

    @Test fun aRowWhoseShowIsUnknownKeepsOneLine() {
        assertEquals(listOf("S2 E7 · Watched"), lines("Low Tide", null, EpisodeCoordinates("aired", 2, 7)))
        assertEquals(listOf("E7 · Watched"), lines("Low Tide", null, EpisodeCoordinates("aired", null, 7)))
        assertEquals(listOf("Series · Watched"), lines("Paper Lanterns", null, null))
    }
}
