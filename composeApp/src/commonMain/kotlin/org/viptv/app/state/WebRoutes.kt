package org.viptv.app.state

import io.ktor.http.decodeURLPart
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.viptv.app.components.destinationLabels
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.SavedNavigation
import org.viptv.app.connection.firstPage
import org.viptv.app.features.settings.SettingsRow
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.MetadataOrigin
import org.viptv.engine.wire.QueryValue

data class TitleLink(
    val kind: String,
    val id: String,
    val provider: String,
    val origin: MetadataOrigin? = null,
    val season: Long? = null,
) {
    fun card(): Card = Card(MediaIdentity(id, kind, emptyList()), provider_id = provider, title = "", badges = emptyList(),
        metadata_origin = origin)

    companion object {
        fun of(card: Card, season: Long? = null): TitleLink {
            val identity = card.parent_identity ?: card.identity
            return TitleLink(identity.kind, identity.id, card.provider_id, card.metadata_origin, season)
        }
    }
}

data class WebLocation(
    val screen: Screen,
    val search: String = "",
    val title: TitleLink? = null,
    val settings: String? = null,
    val browse: BrowseQuery? = null,
)

object WebRoutes {
    private val pages = mapOf(
        Screen.Discover to "discover", Screen.Movies to "movies", Screen.Series to "series", Screen.Anime to "anime",
        Screen.Live to "live", Screen.Calendar to "calendar", Screen.Library to "my-list", Screen.History to "history",
        Screen.ContinueWatching to "continue-watching", Screen.Downloads to "downloads",
    )
    private val pageScreens = pages.entries.associate { (screen, name) -> name to screen }
    private val pageTitles = destinationLabels + mapOf(
        Screen.ContinueWatching to "Continue Watching", Screen.Downloads to "Downloads",
        Screen.Settings to "Settings",
    )

    fun path(location: WebLocation): String = when (location.screen) {
        Screen.Search -> "/search" + query("q" to location.search.takeIf { it.isNotBlank() })
        Screen.Settings -> "/settings" + (location.settings?.let(::settingsSlug)?.let { "/$it" } ?: "")
        Screen.Details, Screen.Player -> location.title?.let { title ->
            val root = if (location.screen == Screen.Player) "watch" else "title"
            "/$root/${segment(title.kind)}/${segment(title.id)}" + query(
                "provider" to title.provider.takeIf { it.isNotEmpty() },
                "origin" to title.origin?.provider_id,
                "connection" to title.origin?.connection_id,
                "incarnation" to title.origin?.incarnation,
                "season" to title.season?.toString(),
            )
        } ?: "/"
        else -> pages[location.screen]?.let { "/$it" + list(location) } ?: "/"
    }

    fun title(location: WebLocation, title: String? = null): String = when (location.screen) {
        Screen.Home -> "VIPTV"
        Screen.Search -> "Search" + location.search.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty() + " · VIPTV"
        Screen.Details, Screen.Player -> title?.takeIf { it.isNotBlank() }?.let { "$it · VIPTV" } ?: "VIPTV"
        else -> pageTitles[location.screen]?.let { "$it · VIPTV" } ?: "VIPTV"
    }

    fun parse(path: String, query: String = ""): WebLocation {
        val parts = path.trim('/').split('/').filter { it.isNotEmpty() }.map { it.decodeURLPart() }
        val parameters = parameters(query)
        return when {
            parts.isEmpty() -> WebLocation(Screen.Home)
            parts.size == 1 && parts[0] in pageScreens -> pageScreens.getValue(parts[0]).let { WebLocation(it, browse = list(it, parameters)) }
            parts.size == 1 && parts[0] == "search" -> WebLocation(Screen.Search, search = parameters["q"].orEmpty())
            parts[0] == "settings" && parts.size <= 2 -> WebLocation(Screen.Settings, settings = parts.getOrNull(1)?.let(::settingsSection))
            parts.size == 3 && parts[0] in setOf("title", "watch") && parts[1].isNotBlank() && parts[2].isNotBlank() -> {
                val origin = parameters["origin"]?.let { MetadataOrigin(it, parameters["connection"], parameters["incarnation"]) }
                val title = TitleLink(parts[1], parts[2], parameters["provider"] ?: origin?.provider_id.orEmpty(), origin,
                    parameters["season"]?.toLongOrNull())
                WebLocation(if (parts[0] == "watch") Screen.Player else Screen.Details, title = title)
            }
            else -> WebLocation(Screen.Home)
        }
    }

    private fun list(location: WebLocation): String = location.browse?.takeIf { location.screen in BROWSE_LISTS }?.let { list ->
        query(
            "type" to list.type.takeIf { location.screen.browseType == null },
            "catalog" to list.catalog,
            "addon" to list.addon_id?.toString(),
            "connection" to list.connection_id.takeIf { list.addon_id == null },
            "genre" to list.genre,
            "q" to list.search,
            "extras" to list.extras.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) },
            "values" to list.values.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) },
        )
    }.orEmpty()

    private fun list(screen: Screen, parameters: Map<String, String>): BrowseQuery? {
        if (screen !in BROWSE_LISTS) return null
        val type = screen.browseType ?: parameters["type"]?.takeIf { it.isNotBlank() } ?: return null
        val list = BrowseQuery(type, parameters["catalog"], parameters["connection"], parameters["addon"]?.toLongOrNull(),
            search = parameters["q"], genre = parameters["genre"], extras = decoded(parameters["extras"]) ?: emptyMap(),
            values = decoded<List<QueryValue>>(parameters["values"]).orEmpty())
        return list.takeIf { screen.browseType == null || it != BrowseQuery(type) }
    }

    private inline fun <reified T> decoded(text: String?): T? =
        text?.let { try { Json.decodeFromString<T>(it) } catch (_: IllegalArgumentException) { null } }

    private fun settingsSlug(section: String): String? =
        SettingsRow.entries.firstOrNull { it.key == section && !it.dangerous }?.let { slug(it.key) }

    private fun settingsSection(slug: String): String? =
        SettingsRow.entries.firstOrNull { !it.dangerous && slug(it.key) == slug }?.key

    private fun slug(text: String) = text.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private fun query(vararg values: Pair<String, String?>): String = values.mapNotNull { (key, value) ->
        value?.let { "$key=${it.encodeURLParameter()}" }
    }.joinToString("&").let { if (it.isEmpty()) "" else "?$it" }

    private fun parameters(query: String): Map<String, String> = query.removePrefix("?").split('&')
        .mapNotNull { pair -> pair.split('=', limit = 2).takeIf { it.size == 2 && it[0].isNotEmpty() } }
        .associate { (key, value) -> key.decodeURLQueryComponent(plusIsSpace = true) to value.decodeURLQueryComponent(plusIsSpace = true) }

    // The backend serves files instead of the app for a last segment with a dot, a 20+ hex name or an asset folder name.
    private fun segment(text: String): String {
        val encoded = text.encodeURLParameter().replace(".", "%2E")
        val assetLike = (encoded.length >= 20 && encoded.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) ||
            encoded in setOf("assets", "composeResources", "static", "fonts", "images", "media", "wasm")
        return if (assetLike) "%" + encoded[0].code.toString(16).uppercase().padStart(2, '0') + encoded.drop(1) else encoded
    }
}

fun ApplicationState.webLocation(): WebLocation? = when (screen) {
    Screen.Discover, Screen.Movies, Screen.Series, Screen.Anime -> WebLocation(screen, browse = openedList())
    Screen.Home, Screen.Live, Screen.Calendar,
    Screen.Library, Screen.History, Screen.ContinueWatching, Screen.Downloads -> WebLocation(screen)
    Screen.Search -> WebLocation(Screen.Search, search = searchTerm)
    Screen.Settings -> WebLocation(Screen.Settings, settings = settingsPage?.section ?: settingsEntrySection)
    Screen.Details, Screen.Sources -> detail?.item?.let { WebLocation(Screen.Details, title = TitleLink.of(it)) }
    Screen.Player -> playedTitleRecord()?.let { record ->
        if (record.screen == Screen.Live.name) WebLocation(Screen.Live)
        else record.detail?.let { WebLocation(Screen.Player, title = TitleLink.of(it, record.season)) }
    }
    else -> null
}

private fun ApplicationState.openedList(): BrowseQuery? {
    val list = browseQuery.firstPage()
    val own = BrowseQuery(screen.browseType ?: defaultDiscoverType())
    if (screen.browseType != null && !list.type.equals(own.type, ignoreCase = true)) return null
    return list.takeIf { it != own && it != own.resolved(browseControls) }
}

fun ApplicationState.webPath(pending: WebLocation?): String? = (webLocation() ?: pending)?.let(WebRoutes::path)

fun ApplicationState.webTitle(pending: WebLocation? = null): String {
    val location = webLocation() ?: pending ?: return "VIPTV"
    val name = when (screen) {
        Screen.Details, Screen.Sources -> detail?.item?.title
        Screen.Player -> playedTitleRecord()?.detail?.title?.takeIf { it.isNotBlank() } ?: sourceTitle?.title
        else -> null
    }
    return WebRoutes.title(location, name)
}

internal fun WebLocation.savedNavigation(): SavedNavigation = when (screen) {
    Screen.Details, Screen.Player -> SavedNavigation(Screen.Details.name, detail = title?.card(), detailReturn = Screen.Home.name,
        season = title?.season)
    Screen.Search -> SavedNavigation(screen.name, search = search)
    Screen.Settings -> SavedNavigation(screen.name, settings = settings)
    else -> SavedNavigation(screen.name, browse)
}
