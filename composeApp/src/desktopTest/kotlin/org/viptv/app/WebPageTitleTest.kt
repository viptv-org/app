package org.viptv.app

import org.viptv.app.components.desktopDestinations
import org.viptv.app.components.phoneDestinations
import org.viptv.app.features.settings.SettingsRow
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.MetadataOrigin
import kotlin.test.*

class WebPageTitleTest {
    private val pages = mapOf(
        Screen.Home to "VIPTV",
        Screen.Discover to "Discover · VIPTV",
        Screen.Movies to "Movies · VIPTV",
        Screen.Series to "Series · VIPTV",
        Screen.Anime to "Anime · VIPTV",
        Screen.Live to "Live · VIPTV",
        Screen.Calendar to "Calendar · VIPTV",
        Screen.Library to "My List · VIPTV",
        Screen.History to "History · VIPTV",
        Screen.ContinueWatching to "Continue Watching · VIPTV",
        Screen.Downloads to "Downloads · VIPTV",
    )
    private val titles = listOf(
        TitleLink("movie", "tt0111161", "stremio"),
        TitleLink("series", "kitsu:1/2 3", "addon:7", MetadataOrigin("addon:7", "c1", "i2"), season = 3),
        TitleLink("media", "images", "stremio"),
    )

    @Test fun everyRouteMapsToItsTitle() {
        for ((screen, title) in pages) assertEquals(title, WebRoutes.title(WebLocation(screen)), "$screen")
        assertEquals("Search · VIPTV", WebRoutes.title(WebLocation(Screen.Search)))
        assertEquals("Search: dune · VIPTV", WebRoutes.title(WebLocation(Screen.Search, search = "dune")))
        assertEquals("Search: a&b=c d+e/é · VIPTV", WebRoutes.title(WebLocation(Screen.Search, search = "a&b=c d+e/é")))
        assertEquals("Settings · VIPTV", WebRoutes.title(WebLocation(Screen.Settings)))
        for (row in SettingsRow.entries.filterNot { it.dangerous }) {
            assertEquals("Settings · VIPTV", WebRoutes.title(WebLocation(Screen.Settings, settings = row.key)), row.key)
        }
        for (link in titles) for (screen in listOf(Screen.Details, Screen.Player)) {
            assertEquals("The Show · VIPTV", WebRoutes.title(WebLocation(screen, title = link), "The Show"), "$screen $link")
        }
        assertEquals("VIPTV", WebRoutes.title(WebLocation(Screen.Details, title = titles[0])))
        assertEquals("VIPTV", WebRoutes.title(WebLocation(Screen.Player, title = titles[0]), "  "))
    }

    @Test fun everyDestinationTabUsesItsNavLabel() {
        for (destination in (desktopDestinations + phoneDestinations).distinctBy { it.screen }) {
            val expected = if (destination.screen == Screen.Home) "VIPTV" else "${destination.label} · VIPTV"
            assertEquals(expected, WebRoutes.title(WebLocation(destination.screen)), "${destination.screen}")
        }
    }

    @Test fun theTitleFollowsTheScreenState() {
        val signedIn = ApplicationState(selectedProfile = "p1")
        assertEquals("VIPTV", signedIn.copy(screen = Screen.Home).webTitle())
        assertEquals("Movies · VIPTV", signedIn.copy(screen = Screen.Movies).webTitle())
        assertEquals("My List · VIPTV", signedIn.copy(screen = Screen.Library).webTitle())
        assertEquals("Search: dune · VIPTV", signedIn.copy(screen = Screen.Search, searchTerm = "dune").webTitle())
        assertEquals("Settings · VIPTV", signedIn.copy(screen = Screen.Settings, settingsPage = SettingsPage("About")).webTitle())

        val film = Card(MediaIdentity("film", "movie", emptyList()), provider_id = "stremio", title = "The Film", badges = emptyList())
        val filmDetail = DetailSnapshot(film, episodes = emptyList())
        assertEquals("The Film · VIPTV", signedIn.copy(screen = Screen.Details, detail = filmDetail).webTitle())
        assertEquals("The Film · VIPTV", signedIn.copy(screen = Screen.Sources, detail = filmDetail).webTitle())
        val playingFilm = signedIn.copy(screen = Screen.Player, detail = filmDetail, sourceTitle = film,
            playback = PlaybackInput("source", "https://fixture.example/film.mkv"))
        assertEquals("The Film · VIPTV", playingFilm.webTitle())
        assertEquals("Live · VIPTV",
            playingFilm.copy(playback = PlaybackInput("channel", "https://fixture.example/live", live = true)).webTitle())

        val show = Card(MediaIdentity("show", "series", emptyList()), provider_id = "addon:1", title = "The Show", badges = emptyList())
        val episode = Card(MediaIdentity("show:2:5", "series", emptyList(), EpisodeCoordinates("aired", 2, 5)),
            provider_id = "addon:1", title = "Five", badges = emptyList(), parent_identity = show.identity)
        val playingEpisode = signedIn.copy(screen = Screen.Player, detail = DetailSnapshot(show, episodes = listOf(episode)),
            sourceTitle = episode, playback = PlaybackInput("source", "https://fixture.example/episode.mkv"))
        assertEquals("The Show · VIPTV", playingEpisode.webTitle())

        assertEquals("Movies · VIPTV", ApplicationState(screen = Screen.Connect).webTitle(WebLocation(Screen.Movies)))
        assertEquals("VIPTV", ApplicationState(screen = Screen.Connect).webTitle())
    }
}
