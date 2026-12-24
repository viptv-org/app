package org.viptv.app

import org.viptv.app.connection.*
import org.viptv.app.features.settings.SettingsRow
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.MetadataOrigin
import org.viptv.engine.wire.QueryValue
import kotlin.test.*

class WebRoutesTest {
    private val pages = mapOf(
        Screen.Home to "/", Screen.Discover to "/discover", Screen.Movies to "/movies", Screen.Series to "/series",
        Screen.Anime to "/anime", Screen.Live to "/live", Screen.Calendar to "/calendar", Screen.Library to "/my-list",
        Screen.History to "/history", Screen.ContinueWatching to "/continue-watching", Screen.Downloads to "/downloads",
    )
    private val titles = listOf(
        TitleLink("movie", "tt0111161", "stremio"),
        TitleLink("series", "kitsu:1/2 3", "addon:7", MetadataOrigin("addon:7", "c1", "i2"), season = 3),
        TitleLink("movie", "com.example.film", "iptv:4", MetadataOrigin("iptv:4")),
        TitleLink("movie", "0123456789abcdef0123456789abcdef01234567", "direct"),
        TitleLink("media", "images", "stremio"),
        TitleLink("anime", "名前 & ?#%", "simkl"),
    )

    private val lists = listOf(
        WebLocation(Screen.Movies, browse = BrowseQuery("movie", "top", addon_id = 2)),
        WebLocation(Screen.Series, browse = BrowseQuery("series", "a&b=c d+e/é", "iptv:4", genre = "Sci-Fi & Fantasy", search = "50%")),
        WebLocation(Screen.Discover, browse = BrowseQuery("documentary", "new", addon_id = 7, extras = mapOf("sort" to "a=b&c"),
            values = listOf(QueryValue("genre", listOf("Drama, Comedy", "\"Mystery\""))))),
        WebLocation(Screen.Discover, browse = BrowseQuery("series")),
    )

    private fun every(): List<WebLocation> = pages.keys.map { WebLocation(it) } + lists +
        listOf(WebLocation(Screen.Search), WebLocation(Screen.Search, search = "dune"), WebLocation(Screen.Search, search = "a&b=c d+e/é"),
            WebLocation(Screen.Settings)) +
        SettingsRow.entries.filter { it.opensPage }.map { WebLocation(Screen.Settings, settings = it.key) } +
        titles.flatMap { listOf(WebLocation(Screen.Details, title = it), WebLocation(Screen.Player, title = it)) }

    private fun roundTrip(path: String): WebLocation = WebRoutes.parse(path.substringBefore('?'), path.substringAfter('?', ""))

    @Test fun everyRouteSurvivesARoundTrip() {
        for (location in every()) {
            val path = WebRoutes.path(location)
            assertEquals(location, roundTrip(path), path)
            assertEquals(path, WebRoutes.path(roundTrip(path)), "$location")
        }
    }

    @Test fun pagesHaveReadablePaths() {
        for ((screen, path) in pages) assertEquals(path, WebRoutes.path(WebLocation(screen)))
        assertEquals("/search?q=the%20wild%20robot", WebRoutes.path(WebLocation(Screen.Search, search = "the wild robot")))
        assertEquals("/settings/subtitles-audio", WebRoutes.path(WebLocation(Screen.Settings, settings = "Subtitles & audio")))
        assertEquals("/title/movie/tt0111161?provider=stremio", WebRoutes.path(WebLocation(Screen.Details, title = titles[0])))
        assertEquals("/watch/movie/tt0111161?provider=stremio", WebRoutes.path(WebLocation(Screen.Player, title = titles[0])))
        assertEquals(WebLocation(Screen.Search, search = "a b"), WebRoutes.parse("/search", "?q=a+b"))
    }

    @Test fun aPageOnItsUsualListKeepsAPlainAddress() {
        val movies = ApplicationState(selectedProfile = "p1", screen = Screen.Movies, browseQuery = BrowseQuery("movie", "top", "addon:2", 2, skip = 24))
        assertEquals("/movies?catalog=top&addon=2", movies.webPath(null))
        val available = FeatureAvailability("Available")
        val controls = DiscoveryControls("stremio", listOf("movie"), emptyList(), listOf(DiscoveryCatalog("top", "Top", "movie", "addon:2", 2),
            DiscoveryCatalog("new", "New", "movie", "addon:2", 2)), available, available, available, available)
        assertEquals("/movies", movies.copy(browseControls = controls).webPath(null))
        assertEquals("/movies?catalog=new&addon=2", movies.copy(browseControls = controls, browseQuery = BrowseQuery("movie", "new", "addon:2", 2)).webPath(null))
        assertEquals("/series", movies.copy(screen = Screen.Series).webPath(null), "a page still opening does not show the last page's list")
        for (query in listOf("extras=%7B", "values=nope", "addon=x"))
            assertEquals(WebLocation(Screen.Movies), WebRoutes.parse("/movies", query), query)
    }

    @Test fun theBackendServesTheAppForEveryRoute() {
        for (location in every()) assertFalse(looksLikeAsset(WebRoutes.path(location)), WebRoutes.path(location))
    }

    @Test fun unknownAndDangerousPathsOpenHome() {
        for (path in listOf("/nope", "/movies/extra", "/title", "/title/movie", "/title//x", "/watch/a/b/c", "/settings/a/b", "/device/x"))
            assertEquals(WebLocation(Screen.Home), WebRoutes.parse(path), path)
        assertEquals(WebLocation(Screen.Settings), WebRoutes.parse("/settings/unknown-section"))
        assertEquals(WebLocation(Screen.Settings), WebRoutes.parse("/settings/sign-out"))
        assertEquals(WebLocation(Screen.Settings), WebRoutes.parse("/settings/delete-account"))
        assertEquals("/settings", WebRoutes.path(WebLocation(Screen.Settings, settings = "Sign out")))
        assertEquals("/settings", WebRoutes.path(WebLocation(Screen.Settings, settings = "Change server")))
    }

    @Test fun theAddressFollowsWhatTheScreenShows() {
        val signedIn = ApplicationState(selectedProfile = "p1")
        for (screen in pages.keys) assertEquals(WebLocation(screen), signedIn.copy(screen = screen).webLocation())
        assertEquals(WebLocation(Screen.Search, search = "dune"), signedIn.copy(screen = Screen.Search, searchTerm = "dune").webLocation())
        assertEquals(WebLocation(Screen.Settings, settings = "About"),
            signedIn.copy(screen = Screen.Settings, settingsPage = SettingsPage("About")).webLocation())
        assertEquals(WebLocation(Screen.Settings, settings = "Add-ons"),
            signedIn.copy(screen = Screen.Settings, settingsEntrySection = "Add-ons").webLocation())

        val show = Card(MediaIdentity("show", "series", emptyList()), provider_id = "addon:1", title = "The Show", badges = emptyList())
        val episode = Card(MediaIdentity("show:2:5", "series", emptyList(), EpisodeCoordinates("aired", 2, 5)),
            provider_id = "addon:1", title = "Five", badges = emptyList(), parent_identity = show.identity)
        val detail = DetailSnapshot(show, episodes = listOf(episode))
        val details = signedIn.copy(screen = Screen.Details, detail = detail)
        assertEquals(WebLocation(Screen.Details, title = TitleLink("series", "show", "addon:1")), details.webLocation())
        assertEquals(details.webLocation(), details.copy(screen = Screen.Sources).webLocation())
        assertNull(signedIn.copy(screen = Screen.Details).webLocation(), "A title still loading keeps the address it came with")

        val playing = signedIn.copy(screen = Screen.Player, sourceTitle = episode, playback = PlaybackInput("s", "https://fixture.example/v.mkv"))
        assertEquals(WebLocation(Screen.Player, title = TitleLink("series", "show", "addon:1", season = 2)), playing.webLocation())
        assertEquals(WebLocation(Screen.Live),
            playing.copy(playback = PlaybackInput("c", "https://fixture.example/live", live = true)).webLocation())

        for (screen in listOf(Screen.Connect, Screen.RecoveryCodes, Screen.Profiles, Screen.ProfilePin, Screen.ProfileEdit))
            assertNull(signedIn.copy(screen = screen).webLocation(), "$screen")
        val pending = WebLocation(Screen.Movies)
        assertEquals("/movies", ApplicationState(screen = Screen.Connect).webPath(pending), "Signing in keeps the link it opened with")
        assertEquals("/calendar", signedIn.copy(screen = Screen.Calendar).webPath(pending))
    }

    private fun looksLikeAsset(path: String): Boolean {
        val bare = path.substringBefore('?')
        val name = bare.substringAfterLast('/')
        if ('.' in name || (name.length >= 20 && name.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' })) return true
        return bare.trimStart('/').split('/').any { it in setOf("assets", "composeResources", "static", "fonts", "images", "media", "wasm") }
    }
}
