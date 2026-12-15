package org.viptv.app.features.settings

import org.viptv.app.connection.SourceProviderChoice

internal enum class SourceProviderCategory(val label: String) {
    Anime("Anime"),
    Movies("Movies"),
    MoviesAndSeries("Movies & TV"),
}

internal data class SourceProviderInfo(val category: SourceProviderCategory, val recommended: Boolean)

internal val RECOMMENDED_PROVIDER_IDS: List<String> = listOf(
    "vidlink2", "playimdb", "2dhive", "itachi", "aniwaves", "reanime",
)

private val ANIME_ONLY_PROVIDER_IDS = setOf(
    "aniwaves", "allwish", "anichan", "anidoor", "anikage", "anikoto", "anikototv",
    "animeflix", "animegg", "animekai", "animesuge", "animotvslash", "hianime",
    "itachi", "2dhive", "nikastream", "reanime",
)

private val MOVIES_ONLY_PROVIDER_IDS = setOf("acermovies")

internal fun SourceProviderChoice.providerInfo(): SourceProviderInfo = SourceProviderInfo(
    category = when (id) {
        in ANIME_ONLY_PROVIDER_IDS -> SourceProviderCategory.Anime
        in MOVIES_ONLY_PROVIDER_IDS -> SourceProviderCategory.Movies
        else -> SourceProviderCategory.MoviesAndSeries
    },
    recommended = id in RECOMMENDED_PROVIDER_IDS,
)
