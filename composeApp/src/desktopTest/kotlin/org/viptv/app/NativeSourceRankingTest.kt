package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.engine.wire.*
import uniffi.viptv_core.SecretStore
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.*

class NativeSourceRankingTest {
    private val card = Card(MediaIdentity("tt1234567", "movie", emptyList()), provider_id = "metadata", title = "Fixture film", badges = emptyList())

    private class Fixture(private val body: (String) -> String = { host ->
        when (host) {
            "cam.example" -> """{"streams":[{"title":"Cam.1080p.mkv","quality_height":1080,"release_type":"cam","url":"https://media.example/cam.mp4"}]}"""
            else -> """{"streams":[{"title":"Clean.720p.mkv","quality_height":720,"url":"https://media.example/clean.mp4"}]}"""
        }
    }) : AutoCloseable {
        val directory = Files.createTempDirectory("viptv-native-source-ranking-")
        val requested = EngineRequests<String>()
        val client = HttpClient(MockEngine { request ->
            requested += request.url.host
            respond(body(request.url.host), headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val secrets = object : SecretStore {
            val values = ConcurrentHashMap<String, String>()
            override fun get(key: String) = values[key]
            override fun put(key: String, value: String) { values[key] = value }
            override fun remove(key: String) { values.remove(key) }
        }
        val local = NativeLocalConnection(storeWithoutSeededAddons(directory.resolve("local.sqlite").toString(), secrets), secrets, client)

        init {
            listOf("cam.example", "good.example").forEach { host ->
                local.engine.installAddon("default", "https://$host/manifest.json",
                    """{"id":"$host","name":"$host","version":"1","resources":["stream"],"types":["movie"]}""")
            }
        }

        override fun close() { local.close(); directory.toFile().deleteRecursively() }
    }

    @Test fun localRankingReturnsBestMatchesAndTheFullyMatchesFlag() = runBlocking<Unit> {
        Fixture().use { fixture ->
            val candidates = fixture.local.fetchLocalSources("default", card).candidates
            val cam = candidates.single { it.release_type == "cam" }
            val clean = candidates.single { it.release_type != "cam" }
            val ranked = fixture.local.rankSources("default", candidates, RankingContext())
            assertEquals(listOf(clean.id, cam.id), ranked.rows.map { it.id }, "The clean source ranks first; the camera release sorts last")
            assertEquals(SourceGroups(listOf(clean.id), clean.id), ranked.groups, "Only the clean source joins Best matches")
            assertTrue(ranked.bestMatchFullyMatches, "The clean direct 720p source matches the default preferences")
        }
    }

    @Test fun rememberedAddonStartsWithoutDispatchingOtherAddons() = runBlocking<Unit> {
        Fixture().use { fixture ->
            val candidates = fixture.local.fetchLocalSources("default", card).candidates
            val clean = candidates.single { it.release_type != "cam" }
            fixture.requested.clear()
            val context = RankingContext(reuse = SourceReuseContext(title = SourceReuseMemory(clean.provider_id)))
            val outcome = fixture.local.discoverSources("default", card, context)
            assertEquals("preferred", outcome.discoveryPhase)
            assertEquals(listOf("good.example"), fixture.requested)
            assertEquals(listOf("Clean.720p.mkv"), outcome.candidates.map { it.label })
            assertTrue(fixture.local.rankSources("default", outcome.candidates, context).reuseReady)
        }
    }

    @Test fun unknownAudioExpandsDiscoveryWithoutReusingTheAttemptedAddon() = runBlocking<Unit> {
        Fixture().use { fixture ->
            val candidates = fixture.local.fetchLocalSources("default", card).candidates
            val clean = candidates.single { it.release_type != "cam" }
            fixture.requested.clear()
            val context = RankingContext(reuse = SourceReuseContext(title = SourceReuseMemory(clean.provider_id, listOf("en"))))
            val outcome = fixture.local.discoverSources("default", card, context)
            assertEquals("fallback", outcome.discoveryPhase)
            assertEquals(listOf("good.example", "cam.example"), fixture.requested)
            assertFalse(fixture.local.rankSources("default", outcome.candidates, context).reuseReady)
        }
    }

    @Test fun anUnknownContextRanksExactlyLikeTheLegacyCall() = runBlocking<Unit> {
        Fixture().use { fixture ->
            val candidates = fixture.local.fetchLocalSources("default", card).candidates
            val legacy = fixture.local.json.parseToJsonElement(fixture.local.engine.rankSources("default",
                fixture.local.json.encodeToString(candidates))).jsonObject
            assertEquals(rankedSourcesResponse(legacy, candidates),
                fixture.local.rankSources("default", candidates, RankingContext()))
        }
    }

    @Test fun aStoredProviderAffinityRanksThatProvidersRowFirstInTheNativeEngine() = runBlocking<Unit> {
        val streams: (String) -> String = { host ->
            """{"streams":[{"title":"Film.2020.1080p.WEB-DL.mkv","quality_height":1080,"url":"https://media.example/$host.mp4"}]}"""
        }
        Fixture(streams).use { fixture ->
            val candidates = fixture.local.fetchLocalSources("default", card).candidates
            assertEquals(2, candidates.size)
            val other = candidates.first()
            val preferred = candidates.last()
            assertNotEquals(other.provider_id, preferred.provider_id)
            assertEquals(other.id, fixture.local.rankSources("default", candidates, RankingContext()).rows.first().id,
                "Equal rows keep the order they were ranked in")
            val affinity = RankingContext(providerAffinity = preferred.provider_id)
            assertEquals(preferred.id, fixture.local.rankSources("default", candidates, affinity).rows.first().id,
                "The profile's provider wins the tie in the vendored engine")
        }
    }

    private fun withAudio(vararg audio: String?, test: suspend (Fixture, (String?) -> SourceCandidate) -> Unit) = runBlocking<Unit> {
        Fixture({ host ->
            val streams = audio.withIndex().filter { (index, _) -> (index % 2 == 0) == (host == "cam.example") }.joinToString(",") { (index, language) ->
                val reported = language?.let { ""","audio_languages":["$it"]""" }.orEmpty()
                """{"title":"Film.2020.1080p.WEB-DL.mkv","quality_height":1080,"url":"https://media.example/$index.mp4"$reported}"""
            }
            """{"streams":[$streams]}"""
        }).use { fixture ->
            val rows = fixture.local.fetchLocalSources("default", card).candidates
            assertEquals(audio.toSet(), rows.map { it.audio_languages.singleOrNull() }.toSet())
            test(fixture) { language -> rows.single { it.audio_languages.singleOrNull() == language } }
        }
    }

    private suspend fun Fixture.ranked(rows: List<SourceCandidate>, context: RankingContext) = local.rankSources("default", rows, context)

    @Test fun originalAudioPrefersAJapaneseTitlesJapaneseSourceOverItsDubs() = withAudio("zh", "en", "ja") { fixture, row ->
        val rows = listOf(row("zh"), row("en"), row("ja"))
        val japanese = fixture.ranked(rows, RankingContext(originalLanguage = "ja"))
        assertEquals(row("ja"), japanese.rows.first())
        assertEquals(row("ja").id, japanese.groups.bestMatchId)
        assertTrue(japanese.bestMatchFullyMatches)
        assertFalse(fixture.ranked(rows.take(2), RankingContext(originalLanguage = "ja")).bestMatchFullyMatches, "A dub never counts as a full match")
        assertEquals(rows, fixture.ranked(rows, RankingContext()).rows, "An unknown language prefers none")
    }

    @Test fun unnamedAudioOnAnEnglishTitleCountsAsTheEnglishTheProfileWants() = withAudio(null, "en") { fixture, row ->
        fixture.local.updateProfilePreferences("default", fixture.local.profilePreferences("default").revision,
            ProfilePreferences(preferred_audio_language = "en"))
        val rows = listOf(row(null), row("en"))
        assertEquals(rows, fixture.ranked(rows, RankingContext(originalLanguage = "en")).rows)
        assertEquals(rows.reversed(), fixture.ranked(rows, RankingContext()).rows)
    }

    @Test fun theTitlesSavedAudioChoiceBeatsItsOriginalLanguage() = withAudio("ja", "en") { fixture, row ->
        val saved = SourceReuseContext(title = SourceReuseMemory(row("en").provider_id, listOf("en")))
        val ranked = fixture.ranked(listOf(row("en"), row("ja")), RankingContext(originalLanguage = "ja", reuse = saved))
        assertEquals(row("ja"), ranked.rows.first(), "The language still orders the list")
        assertEquals(row("en"), ranked.orderedStartCandidates(memory = true).first())
    }

    @Test fun aReleaseWithOnlyChineseSubtitlesNeverBeatsOneThatDoesNotSay() = runBlocking<Unit> {
        val streams: (String) -> String = { host ->
            when (host) {
                "cam.example" -> """{"streams":[{"name":"1080p","title":"[Nekomoe kissaten] Show - 11 [1080p][简日双语].mp4","url":"https://media.example/chinese.mp4",
                    "behaviorHints":{"bingeGroup":"1080p|Nekomoe"}}]}"""
                else -> """{"streams":[{"name":"720p","title":"[SubsPlease] Show - 11 (720p).mkv","url":"https://media.example/plain.mkv"}]}"""
            }
        }
        Fixture(streams).use { fixture ->
            val candidates = fixture.local.fetchLocalSources("default", card).candidates
            val chinese = candidates.single { it.quality_height == 1080L }
            val plain = candidates.single { it.quality_height == 720L }
            assertEquals(listOf("zh", "ja"), chinese.subtitle_languages)
            assertEquals(emptyList(), plain.subtitle_languages)
            val remembered = RankingContext(seriesMemory = SeriesMemory(chinese.provider_id, assertNotNull(chinese.binge_group)))
            listOf(RankingContext(), remembered).forEach { context ->
                val ranked = fixture.local.rankSources("default", candidates, context)
                assertEquals(listOf(plain.id, chinese.id), ranked.rows.map { it.id })
                assertEquals(SourceGroups(listOf(plain.id), plain.id), ranked.groups)
            }
        }
    }

    @Test fun aSoftwareOnlyCodecRanksBelowOneTheHardwareDecodes() = runBlocking<Unit> {
        val streams: (String) -> String = { host ->
            when (host) {
                "cam.example" -> """{"streams":[{"title":"Film.2020.2160p.WEB-DL.AV1.mkv","quality_height":2160,"url":"https://media.example/av1.mp4"}]}"""
                else -> """{"streams":[{"title":"Film.2020.1080p.WEB-DL.AVC.mkv","quality_height":1080,"url":"https://media.example/avc.mp4"}]}"""
            }
        }
        Fixture(streams).use { fixture ->
            val candidates = fixture.local.fetchLocalSources("default", card).candidates
            val av1 = candidates.single { it.video_codec == "av1" }
            val avc = candidates.single { it.video_codec == "avc" }
            suspend fun ranked(decoder: VideoCodecSupport) = fixture.local.rankSources("default", candidates, RankingContext(
                device = DeviceCapability(videoCodecs = listOf(VideoCodecSupport("avc", DecodeSupport.SUPPORTED, 2160), decoder))))
            val hardware = VideoCodecSupport("av1", DecodeSupport.SUPPORTED, 2160)
            assertEquals(listOf(av1.id, avc.id), ranked(hardware).rows.map { it.id })
            assertEquals(listOf(avc.id, av1.id), ranked(hardware.copy(maxHeight = 1080)).rows.map { it.id }, "The hardware height limit still applies")
            val software = ranked(VideoCodecSupport("av1", DecodeSupport.SUPPORTED, softwareOnly = true))
            assertEquals(listOf(avc.id, av1.id), software.rows.map { it.id })
            assertEquals(listOf(avc.id, av1.id), software.groups.bestMatches, "A risky row can still be tried")
        }
    }

    @Test fun anUnsupportedCodecLeavesTheBestMatches() = runBlocking<Unit> {
        val streams: (String) -> String = { host ->
            when (host) {
                "cam.example" -> """{"streams":[{"title":"Film.2020.2160p.HEVC.mkv","quality_height":2160,"url":"https://media.example/hevc.mp4"}]}"""
                else -> """{"streams":[{"title":"Film.2020.2160p.AVC.mkv","quality_height":2160,"url":"https://media.example/avc.mp4"}]}"""
            }
        }
        Fixture(streams).use { fixture ->
            val candidates = fixture.local.fetchLocalSources("default", card).candidates
            val hevc = candidates.single { it.video_codec == "hevc" }
            val avc = candidates.single { it.video_codec == "avc" }
            val context = RankingContext(device = DeviceCapability(videoCodecs = listOf(
                VideoCodecSupport("hevc", DecodeSupport.UNSUPPORTED),
                VideoCodecSupport("avc", DecodeSupport.SUPPORTED, 2160))))
            val ranked = fixture.local.rankSources("default", candidates, context)
            assertEquals(listOf(avc.id, hevc.id), ranked.rows.map { it.id }, "The undecodable codec sorts last")
            assertEquals(listOf(avc.id), ranked.groups.bestMatches)
        }
    }
}