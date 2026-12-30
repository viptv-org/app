package org.viptv.app

import org.viptv.app.connection.cardLookupKey
import org.viptv.app.features.home.homeShelfCards
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertEquals

class HomeShelfCardsTest {
    private fun film(id: String, title: String, year: Long) = Card(
        MediaIdentity(id, "movie", emptyList()), metadata = CardMetadata(year),
        provider_id = "catalog", title = title, badges = emptyList())

    private val original = film("original", "The Harbour", 1979)
    private val duplicate = film("duplicate", "  THE HARBOUR ", 1979)
    private val remake = film("remake", "The Harbour", 2026)
    private val renamed = duplicate.copy(title = "Harbour Lights")
    private val row = listOf(original, duplicate, remake, renamed, original)

    @Test fun phoneShelvesKeepTheFirstIdentityBeforeMergingMatchingTitlesAndYears() {
        val shelf = homeShelfCards(row, distinctTitles = true)
        assertEquals(listOf(original, remake), shelf.cards)
        assertEquals(listOf(cardLookupKey(original), cardLookupKey(remake)), shelf.keys)
    }

    @Test fun tvShelvesKeepDifferentIdentitiesEvenWhenTheFilmHasTheSameNameAndYear() {
        val shelf = homeShelfCards(row, distinctTitles = false)
        assertEquals(listOf(original, duplicate, remake), shelf.cards)
        assertEquals(listOf(cardLookupKey(original), cardLookupKey(duplicate), cardLookupKey(remake)), shelf.keys)
    }
}
