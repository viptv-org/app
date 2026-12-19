package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.viptv.app.connection.GenreChoice
import org.viptv.app.connection.availableTypes
import org.viptv.app.connection.discoveryControls
import org.viptv.app.connection.genreChoices
import org.viptv.engine.wire.Scope

data class HomeGenres(val profile: String, val home: Scope?, val homeRevision: Long?, val choices: List<GenreChoice>)

private const val HOME_GENRE_TYPE = "movie"

fun ApplicationController.loadHomeGenres() {
    val state = mutable.value
    val profile = state.selectedProfile ?: return
    if (state.home == null) return
    val home = state.home?.scope
    val revision = state.home?.revision
    if (state.homeGenres.let { it != null && it.profile == profile && it.home == home && it.homeRevision == revision }) return
    val device = local
    val remote = connection
    val summary = if (device == null) remote?.v4DiscoverySummary else null
    if (summary != null && summary.homeGenres.isNotEmpty()) {
        val choices = summary.homeGenres.map { g ->
            GenreChoice(label = g, query = org.viptv.app.connection.BrowseQuery(type = HOME_GENRE_TYPE, genre = g))
        }
        updateState { next ->
            next.copy(
                homeGenres = HomeGenres(profile, home, revision, choices),
                discoveryMediaTypes = summary.mediaTypes.takeIf { it.isNotEmpty() } ?: next.discoveryMediaTypes,
            )
        }
        return
    }
    scope.launch {
        val controls = try {
            device?.discoveryControls(profile, HOME_GENRE_TYPE) ?: remote?.discoveryControls(HOME_GENRE_TYPE) ?: return@launch
        } catch (error: CancellationException) { throw error } catch (_: Exception) { return@launch }
        if (local !== device || connection !== remote || mutable.value.selectedProfile != profile) return@launch
        updateState { next ->
            next.copy(
                homeGenres = HomeGenres(profile, home, revision, controls.genreChoices(HOME_GENRE_TYPE)),
                discoveryMediaTypes = controls.availableTypes(),
            )
        }
    }
}

fun ApplicationController.browseGenre(choice: GenreChoice) = navigate(Screen.Discover, browse = choice.query)
