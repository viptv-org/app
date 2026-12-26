package org.viptv.app.features.player

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.connection.seasonNumber
import org.viptv.app.connection.sameLookupIdentity
import org.viptv.app.state.validNextEpisode
import org.viptv.engine.wire.Card

internal fun phonePlaybackEpisodes(current: Card?, episodes: List<Card>): List<Card> {
    val parent = current?.parent_identity ?: return emptyList()
    return episodes.filter { it.identity.kind == "series" && it.identity.episode != null &&
        it.parent_identity?.let { identity -> sameLookupIdentity(identity, parent) } == true &&
        it.provider_id == current.provider_id && it.metadata_origin == current.metadata_origin }
        .distinctBy(::cardLookupKey)
}

internal fun nextEpisodeAfter(current: Card?, episodes: List<Card>): Card? {
    val here = current ?: return null
    val ordered = orderedEpisodes(here, episodes)
    val index = ordered.indexOfFirst { cardLookupKey(it) == cardLookupKey(here) }
    return ordered.getOrNull(index + 1)?.takeIf { index >= 0 && validNextEpisode(here, it) }
}

internal fun previousEpisodeBefore(current: Card?, episodes: List<Card>): Card? {
    val here = current ?: return null
    val ordered = orderedEpisodes(here, episodes)
    val index = ordered.indexOfFirst { cardLookupKey(it) == cardLookupKey(here) }
    return ordered.getOrNull(index - 1)?.takeIf { index > 0 && validNextEpisode(it, here) }
}

private fun orderedEpisodes(current: Card, episodes: List<Card>): List<Card> =
    phonePlaybackEpisodes(current, episodes).sortedWith(
        compareBy<Card> { it.identity.episode?.seasonNumber() ?: 1L }.thenBy { it.identity.episode?.episode ?: 0L })

@Composable
internal fun PhoneEpisodePicker(current: Card?, episodes: List<Card>, choose: (Card) -> Unit, close: () -> Unit,
    insets: WindowInsets, phone: Boolean = true, show: String? = null, memory: EpisodePickerMemory = remember { EpisodePickerMemory() }) {
    val state = LocalEpisodePicker.current
    PlayerEpisodeRows(current, episodes, if (phone) EpisodePickerLayout.Phone else EpisodePickerLayout.Desktop,
        1f, show, insets, memory, state.metadata, state.pending, state.failed, choose, close, state.retryMetadata)
}
