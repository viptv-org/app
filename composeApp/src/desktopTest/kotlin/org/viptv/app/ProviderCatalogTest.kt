package org.viptv.app

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.viptv.app.connection.SourceCredentialField
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceProviderChoice
import org.viptv.app.features.settings.*
import kotlin.test.*

class ProviderCatalogTest {
    private val allProviderIds = listOf(
        "aniwaves", "allwish", "anidoor", "anikage", "anikoto", "animeflix", "animegg",
        "animekai", "hianime", "itachi", "2dhive", "cinewave", "imdbplay", "moviebox",
        "necro", "netlio", "nowhdtime", "peckle", "primeshows", "vidfast", "vidking",
        "vidsrcsbs", "vidzee", "watchseries", "anichan", "anikototv", "animesuge",
        "animotvslash", "nikastream", "reanime", "streamxtv", "acermovies", "atlantic",
        "cineby", "cinebyrocks", "cinejoyaio", "framextv", "playimdb", "raflix",
        "rivestream", "stellar", "videasy", "videasyto", "vidlink2", "vixsrc", "zxcstream",
    )
    private val animeOnlyIds = setOf(
        "aniwaves", "allwish", "anichan", "anidoor", "anikage", "anikoto", "anikototv",
        "animeflix", "animegg", "animekai", "animesuge", "animotvslash", "hianime",
        "itachi", "2dhive", "nikastream", "reanime",
    )

    private fun choices(ids: List<String> = allProviderIds) =
        ids.map { SourceProviderChoice(it, it.replaceFirstChar { char -> char.uppercase() }) }

    private fun schema(
        choices: List<SourceProviderChoice> = choices(),
        connectionId: String? = null,
        savedProviders: List<String> = emptyList(),
        maximumProviders: Int = 12,
    ) = SourceIntegrationSchema(
        "vsources", "VIPTV Sources", if (connectionId == null) "NeedsConfiguration" else "Ready",
        runtime_enabled = true,
        credential_fields = listOf(SourceCredentialField("tmdb_api_key", "TMDB API key", required = true, secret = true)),
        connection_id = connectionId,
        provider_choices = choices,
        maximum_providers = maximumProviders,
        saved_provider_count = savedProviders.size.takeIf { connectionId != null && it > 0 },
        saved_providers = savedProviders,
    )

    @Test fun animeOnlyProvidersAreLabeledAnimeAndMoviesOnlyIsMovies() {
        val info = choices().associate { it.id to it.providerInfo() }
        assertEquals(allProviderIds.size, info.size)
        assertEquals(animeOnlyIds, info.filterValues { it.category == SourceProviderCategory.Anime }.keys)
        assertEquals(SourceProviderCategory.Movies, info.getValue("acermovies").category)
        assertEquals(SourceProviderCategory.MoviesAndSeries, info.getValue("streamxtv").category)
        assertEquals(SourceProviderCategory.MoviesAndSeries, info.getValue("vidlink2").category)
        val unknown = SourceProviderChoice("future-provider", "Future provider").providerInfo()
        assertEquals(SourceProviderInfo(SourceProviderCategory.MoviesAndSeries, false), unknown)
    }

    @Test fun recommendedProvidersMatchTheVerifiedSelection() {
        assertEquals(listOf("vidlink2", "playimdb", "2dhive", "itachi", "aniwaves", "reanime"), RECOMMENDED_PROVIDER_IDS)
        assertEquals(RECOMMENDED_PROVIDER_IDS.toSet(),
            choices().filter { it.providerInfo().recommended }.map { it.id }.toSet())
    }

    @Test fun newConfigurationDefaultsToCuratedRecommendedSetInsteadOfAllProviders() {
        val schema = schema()
        assertEquals(RECOMMENDED_PROVIDER_IDS.toSet(), schema.initialProviders())
        val saved = schema.configuration(emptyMap(), schema.initialProviders())
        val savedIds = saved.getValue("providers").jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals(RECOMMENDED_PROVIDER_IDS.toSet(), savedIds)
        assertTrue(savedIds.size < allProviderIds.size)
    }

    @Test fun legacyAllProviderSelectionFallsBackToCuratedSet() {
        val schema = schema(connectionId = "vsources:7", savedProviders = allProviderIds)
        assertEquals(RECOMMENDED_PROVIDER_IDS.toSet(), schema.initialProviders())
    }

    @Test fun savedSelectionWinsAndRoundTripsThroughConfiguration() {
        val saved = listOf("vidsrcsbs", "reanime", "aniwaves")
        val schema = schema(connectionId = "vsources:7", savedProviders = saved)
        assertEquals(saved.toSet(), schema.initialProviders())
        val config = schema.configuration(emptyMap(), schema.initialProviders())
        val ids = config.getValue("providers").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(saved.toSet(), ids.toSet())
        val reopened = schema.copy(saved_providers = ids, saved_provider_count = ids.size)
        assertEquals(saved.toSet(), reopened.initialProviders())
    }

    @Test fun emptySelectionResolvesToCuratedDefaultWhenSaving() {
        val schema = schema()
        val config = schema.configuration(emptyMap(), emptySet())
        val savedIds = config.getValue("providers").jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals(RECOMMENDED_PROVIDER_IDS.toSet(), savedIds)
    }

    @Test fun recommendedDefaultRespectsTheMaximumProviderLimit() {
        val schema = schema(maximumProviders = 3)
        assertEquals(setOf("vidlink2", "playimdb", "2dhive"), schema.initialProviders())
        val savedIds = schema.configuration(emptyMap(), emptySet()).getValue("providers").jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals(setOf("vidlink2", "playimdb", "2dhive"), savedIds)
    }

}
