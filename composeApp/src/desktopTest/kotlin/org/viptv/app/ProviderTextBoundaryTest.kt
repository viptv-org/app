package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.details.heroStarring
import org.viptv.engine.wire.*
import java.io.File
import kotlin.test.*

class ProviderTextBoundaryTest {
    private val codec = Json { ignoreUnknownKeys = true }

    private val detailBody = """
        {"item":{"identity":{"id":"tt0063350","kind":"movie","ids":[]},"provider_id":"cinemeta",
          "title":"Night of the Living Dead &amp; Friends","description":"<p>Ghouls &amp; <i>neighbours</i>.</p>",
          "poster":"https://img.example/p.jpg?w=1&amp;h=2","badges":[],
          "metadata":{"cast":["Duane Jones","Judith O&apos;Dea","Karl Hardman"],"genres":["Horror &amp; Thriller"]}},
         "episodes":[{"identity":{"id":"tt1:1:1","kind":"episode","ids":[]},"provider_id":"cinemeta",
          "title":"Chapter One: &#8220;They&#39;re Coming&#8221;","badges":[]}]}
    """.trimIndent()

    @Test fun entitiesInCastTitlesAndEpisodeNamesDecodeWhereTheResponseArrives() = runBlocking {
        val client = HttpClient(MockEngine { respond(detailBody, headers = headersOf(HttpHeaders.ContentType, "application/json")) }) { configureTransport() }
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val detail = codec.decodeFromJsonElement<DetailSnapshot>(connection.call("/api/detail"))
        connection.close()

        assertEquals("Duane Jones, Judith O'Dea, Karl Hardman", detail.item.heroStarring())
        assertEquals("Night of the Living Dead & Friends", detail.item.title)
        assertEquals("Chapter One: “They're Coming”", detail.episodes.single().title)
        assertEquals("Ghouls & neighbours.", detail.item.description)
        assertEquals(listOf("Horror & Thriller"), detail.item.metadata?.genres)
        assertEquals("https://img.example/p.jpg?w=1&amp;h=2", detail.item.poster)
    }

    @Test fun localEngineOutputDecodesThroughTheSameBoundary() {
        val detail = codec.decodeProviderModel<DetailSnapshot>(detailBody)
        assertEquals("Duane Jones, Judith O'Dea, Karl Hardman", detail.item.heroStarring())
        assertEquals("Chapter One: “They're Coming”", detail.episodes.single().title)
    }

    @Test fun eachValueIsDecodedOnceAndUnchangedTreesAreShared() {
        val escaped = JsonObject(mapOf("title" to JsonPrimitive("&amp;amp;"), "id" to JsonPrimitive("a&amp;b")))
        val decoded = escaped.decodeProviderText().jsonObject
        assertEquals("&amp;", decoded.getValue("title").jsonPrimitive.content)
        assertEquals("a&amp;b", decoded.getValue("id").jsonPrimitive.content)
        val plain = buildJsonObject { put("title", "Tom & Jerry"); putJsonArray("cast") { add("Plain Name") } }
        assertSame(plain, plain.decodeProviderText())
    }

    private val providerModels: List<KSerializer<*>> = listOf(
        HomeSnapshot.serializer(), DetailSnapshot.serializer(), org.viptv.engine.wire.CatalogPage.serializer(), org.viptv.engine.wire.LibrarySnapshot.serializer(),
        LivePage.serializer(), LiveGuide.serializer(), ContinuationPage.serializer(), HistoryEntry.serializer(),
        SearchSnapshot.serializer(), CalendarPage.serializer(), NextEpisodeResult.serializer(),
        SourceCandidate.serializer(), SubtitleSnapshot.serializer(),
    )

    private val notShownText = setOf(
        "id", "kind", "namespace", "value", "edition", "order", "category", "provider_id", "connection_id", "incarnation",
        "account_id", "profile_id", "plugin_id", "private_profile_id", "group_id", "group_ids", "channel_id", "lineup_id",
        "poster", "landscape", "logo", "next_cursor", "released_at_date", "error_code", "message", "reason", "mode",
        "health", "quality_label", "epg_source", "source", "sort", "show", "type", "status", "genre", "rated", "added",
        "values", "audio_languages", "subtitle_languages", "release_type", "dynamic_range", "audio_flags", "delivery",
        "video_codec", "dv_base_layer", "binge_group", "source_fingerprint", "container", "audio_codecs", "source_id",
        "delivery_format", "language", "original_language", "date", "released", "item_id", "media_type", "video_id", "sources", "state",
    )

    @Test fun everyProviderStringIsEitherDecodedOrNeverShown() {
        val decoded = ProviderTextKeys + PROVIDER_PROSE_KEY
        val unclassified = sortedSetOf<String>()
        val seen = mutableSetOf<String>()
        fun walk(descriptor: SerialDescriptor) {
            if (!seen.add(descriptor.serialName)) return
            descriptor.elementNames.zip(descriptor.elementDescriptors.toList()).forEach { (name, element) ->
                val leaf = if (element.kind == StructureKind.LIST) element.getElementDescriptor(0) else element
                if (leaf.kind == PrimitiveKind.STRING && name !in decoded && name !in notShownText) unclassified += "${descriptor.serialName}.$name"
                if (leaf.kind is StructureKind) walk(leaf)
            }
        }
        providerModels.forEach { walk(it.descriptor) }
        assertEquals(emptySet(), unclassified, "classify each provider string: add display text to ProviderTextKeys, the rest to notShownText")
    }

    private val sourceRoot = File("src")
    private fun sources(path: String, sets: List<String>? = null) = sourceRoot.listFiles().orEmpty()
        .filter { sets == null || it.name in sets }.map { File(it, "kotlin/org/viptv/app/$path") }
        .filter { it.isDirectory }.flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }

    private val rawParsesOutsideCatalog = mapOf(
        "RemoteConnection.kt" to 2, "AccountTotp.kt" to 1, "RemoteSearch.kt" to 1, "RemoteRevisions.kt" to 1, "TitleResolution.kt" to 1,
        "RemoteDevicePairing.kt" to 2, "NativeTorrents.kt" to 6, "NativeLocalConnection.kt" to 3, "NativeLocalSources.kt" to 5,
        "NativeLocalDetails.kt" to 1, "NativeLocalBrowse.kt" to 1, "NativeMergedSources.kt" to 1, "NativeSourceIntegrations.kt" to 1,
        "NativeHomeEnrichment.kt" to 1, "SourceIntegrationErrors.native.kt" to 1,
    )

    @Test fun everyResponseThatCarriesCatalogTextPassesTheBoundary() {
        assertTrue(sourceRoot.isDirectory, "run from the composeApp module")
        val files = sources("connection", listOf("commonMain", "nativePlayerMain"))
        val rawParses = files.associate { file ->
            file.name to file.readLines().count { "parseToJsonElement(" in it && "decodeProviderText()" !in it }
        }.filterValues { it > 0 }
        val drift = (rawParses.keys + rawParsesOutsideCatalog.keys).sorted()
            .filter { rawParses[it] != rawParsesOutsideCatalog[it] }
            .map { "$it: ${rawParses[it] ?: 0} raw parseToJsonElement call(s), map expects ${rawParsesOutsideCatalog[it] ?: 0}" }
        assertEquals(emptyList(), drift, "for each file: if a response it parses carries text the UI shows, call .decodeProviderText() " +
            "on the parsed element; if it carries none (ids, tokens, errors), set its count in rawParsesOutsideCatalog in ProviderTextBoundaryTest")
        val rawEngineDecodes = files.filter { it.path.contains("nativePlayerMain") && it.name != "NativeRemoteSessionStore.kt" }
            .flatMap { file -> file.readLines().withIndex().filter { "decodeFromString" in it.value }.map { "${file.name}:${it.index + 1}" } }
        assertEquals(emptyList(), rawEngineDecodes, "engine output decodes through Json.decodeProviderModel")
    }

    @Test fun screensNeverDecodeProviderMarkupThemselves() {
        val decoding = Regex("""providerPlainText|decodeHtmlEntities|providerText\(""")
        val found = sources("features").flatMap { file ->
            file.readLines().withIndex().filter { decoding.containsMatchIn(it.value) }.map { "${file.name}:${it.index + 1}" }
        }
        assertEquals(emptyList(), found, "provider text is decoded once in connection/ProviderText.kt")
    }
}
