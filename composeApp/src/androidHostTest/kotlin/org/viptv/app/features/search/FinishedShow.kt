package org.viptv.app.features.search

import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.ExternalId
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.MetadataOrigin

internal object FinishedShow {
    private val series = Card(MediaIdentity("tt10000001", "series", listOf(ExternalId("imdb", "tt10000001"))), provider_id = "addon:4",
        title = "Harbour Lights", badges = emptyList(), metadata_origin = MetadataOrigin("stremio", "addon:4", "c".repeat(32)))

    private fun episode(number: Long) = series.copy(
        identity = MediaIdentity("tt10000001:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = series.identity, title = "Chapter $number", released_at_millis = 1_000_000_000_000L + number)

    val finished = episode(1).copy(title = series.title, subtitle = "S1 E1 · Chapter 1", badges = listOf("Watched"))
    val next = episode(2)
    val detail = DetailSnapshot(series, episodes = listOf(episode(1).copy(badges = listOf("Watched")), next), next_cursor = null,
        seasons = listOf(EpisodeSeason(1, 2, 0)))
}
