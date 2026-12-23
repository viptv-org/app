package org.viptv.app.features.search

import android.app.SearchManager
import android.content.Intent
import android.provider.MediaStore
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.offerSystemSearch

object AndroidSystemSearch {
    fun open(controller: ApplicationController?, intent: Intent) {
        controller ?: return
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val play = when (intent.action) {
            Intent.ACTION_SEARCH -> false
            MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH -> true
            else -> return
        }
        val query = runCatching { intent.getStringExtra(SearchManager.QUERY) }.getOrNull().orEmpty()
        controller.offerSystemSearch(query, play)
    }
}
