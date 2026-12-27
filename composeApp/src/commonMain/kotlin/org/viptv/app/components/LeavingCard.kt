package org.viptv.app.components

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.state.MutationTarget
import org.viptv.engine.wire.Card

// Read [card] inside a list item, never beside the list: cards composed again while the list is measured can close a menu there, which crashes the scene.
@Stable
internal class LeavingCard(private val target: (Card) -> MutationTarget) {
    var card by mutableStateOf<Card?>(null)
    private val view = BringIntoViewRequester()

    @Composable
    fun RevealOnReturn() { rememberFailureReveal(card?.let(target), view) }

    fun place(other: Card): Modifier =
        if (card?.let(::cardLookupKey) == cardLookupKey(other)) Modifier.bringIntoViewRequester(view) else Modifier
}
