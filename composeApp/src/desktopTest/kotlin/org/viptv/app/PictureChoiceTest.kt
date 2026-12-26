package org.viptv.app

import coil3.network.HttpException
import coil3.network.NetworkResponse
import kotlinx.serialization.json.*
import org.viptv.app.components.*
import org.viptv.app.connection.hydrateV4CardJson
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource

class PictureChoiceTest {
    private val run = "choice-${runs.incrementAndGet()}"
    private val still = "https://art.example/$run/still"
    private val background = "https://art.example/$run/background"
    private val poster = "https://art.example/$run/poster"
    private val missing = HttpException(NetworkResponse(code = 404))
    private val stumble = IOException("the connection dropped")
    private val show = MediaIdentity(run, "series", emptyList())

    private fun card(landscape: String? = still, poster: String? = this.poster) = Card(MediaIdentity("$run:1:4", "series", emptyList()),
        provider_id = "fixture", title = "Harbour Lights", badges = emptyList(), landscape = landscape, poster = poster, parent_identity = show)
    private fun choice(vararg urls: String) = PictureChoice { urls.map { CardArt(it) } }

    @BeforeTest @AfterTest fun forgetBackgrounds() = useArtworkMemory(null)

    @Test fun aWidePictureComesFromTheStillThenTheBackgroundThenThePoster() {
        ShowBackgrounds.learn(run, background)
        for (frame in listOf(PictureFrame.Wide, PictureFrame.Backdrop))
            assertEquals(listOf(CardArt(still), CardArt(background), CardArt(poster, poster = true)), card().artFor(frame))
        assertEquals(listOf(CardArt(poster, poster = true)), card().artFor(PictureFrame.Poster))
        assertEquals(listOf(CardArt(poster, poster = true), CardArt(still), CardArt(background)), card().artFor(PictureFrame.PosterThumbnail))
    }

    @Test fun emptyRepeatedAndMissingPicturesAreLeftOut() {
        assertEquals(listOf(CardArt(poster, poster = true)), card(landscape = " ").artFor(PictureFrame.Wide))
        assertEquals(emptyList(), card(landscape = "", poster = null).artFor(PictureFrame.Wide))
        ShowBackgrounds.learn(run, still)
        assertEquals(listOf(CardArt(still), CardArt(poster, poster = true)), card().artFor(PictureFrame.Wide))
        GoneArtwork.record(still)
        assertEquals(listOf(CardArt(poster, poster = true)), card().artFor(PictureFrame.Wide))
    }

    @Test fun aMissingPictureGivesWayAtOnceAndThePlateWaitsForTheLast() {
        val choice = choice(still, background)
        assertFalse(choice.missing, "a picture that is loading is not missing")
        choice.fail(still, missing)
        assertEquals(background, choice.art?.url)
        assertFalse(choice.missing, "the background is still to come")
        choice.fail(background, missing)
        assertNull(choice.art)
        assertTrue(choice.missing, "nothing is left")
        assertTrue(GoneArtwork.contains(still) && GoneArtwork.contains(background))
    }

    @Test fun aPictureThatStumblesIsAskedAgainBeforeTheNext() {
        val choice = choice(still, background)
        repeat(ART_ATTEMPTS - 1) { failed ->
            choice.fail(still, stumble)
            assertEquals(still, choice.art?.url)
            assertEquals(failed + 1, choice.retry)
            assertFalse(choice.missing, "the background is still to come")
            choice.again()
        }
        choice.fail(still, stumble)
        assertEquals(background, choice.art?.url)
        assertFalse(GoneArtwork.contains(still), "a dropped connection does not make a picture missing")
    }

    @Test fun theLastPictureShowsThePlateWhileItIsRetriedAndDropsItOnceItLoads() {
        val choice = choice(poster)
        choice.fail(poster, stumble)
        assertTrue(choice.missing)
        assertEquals(1, choice.retry)
        choice.ready()
        assertFalse(choice.missing)
        assertEquals(poster, choice.art?.url)
    }

    @Test fun aFailureReportedTwiceForOneAttemptIsCountedOnce() {
        val choice = choice(still, background)
        choice.fail(still, stumble)
        choice.fail(still, stumble)
        assertEquals(still, choice.art?.url)
        assertEquals(1, choice.retry, "one attempt is one failure")
        choice.again()
        choice.fail(still, stumble)
        choice.fail(still, stumble)
        assertEquals(still, choice.art?.url)
        assertEquals(2, choice.retry)
        choice.again()
        choice.fail(still, stumble)
        assertEquals(background, choice.art?.url, "the retries run out before the next picture")
    }

    @Test fun aLateReportForAnEarlierPictureIsIgnored() {
        val choice = choice(still, background)
        choice.fail(still, missing)
        choice.fail(still, missing)
        assertEquals(background, choice.art?.url)
        assertFalse(GoneArtwork.contains(background))
    }

    @Test fun aMissingPictureIsAskedAgainOnceItsTimeIsUp() {
        val time = TestTimeSource()
        val memory = GoneArtworkMemory(time)
        memory.record(still)
        time += GONE_ARTWORK_LIFETIME - 1.minutes
        assertTrue(memory.contains(still), "known missing")
        time += 1.minutes
        assertFalse(memory.contains(still), "a picture added later is picked up")
        assertFalse(memory.contains(null))
    }

    @Test fun aShowTeachesItsBackgroundAndAnEpisodeOrFilmDoesNot() {
        ShowBackgrounds.learn(card())
        assertNull(ShowBackgrounds[run])
        ShowBackgrounds.learn(card().copy(identity = MediaIdentity(run, "movie", emptyList()), parent_identity = null))
        assertNull(ShowBackgrounds[run])
        ShowBackgrounds.learn(card(landscape = background).copy(identity = show, parent_identity = null))
        assertEquals(background, ShowBackgrounds[run])
    }

    @Test fun theServersBackgroundForAnEpisodeIsLearnedWithoutChangingTheCard() {
        fun hydrated(extra: JsonObjectBuilder.() -> Unit) = hydrateV4CardJson(buildJsonObject {
            putJsonObject("identity") {
                put("id", "$run:1:4"); put("kind", "series"); putJsonArray("ids") {}
                putJsonObject("episode") { put("order", "aired"); put("season", 1); put("episode", 4) }
            }
            putJsonObject("parent_identity") { put("id", run); put("kind", "series"); putJsonArray("ids") {} }
            put("provider_id", "fixture"); put("title", "Harbour Lights"); put("landscape", still); put("poster", poster)
            extra()
        }, emptyList(), ShowBackgrounds)
        val json = Json { ignoreUnknownKeys = true }
        val plain = json.decodeFromJsonElement<Card>(hydrated {})
        assertNull(ShowBackgrounds[run], "an episode's still is not its show's background")
        assertEquals(plain, json.decodeFromJsonElement<Card>(hydrated { put("background", background) }))
        assertEquals(background, ShowBackgrounds[run])
    }

    @Test fun aShowCardOnlySuggestsABackgroundTheServerHasNotNamed() {
        fun learn(landscape: String) = hydrateV4CardJson(buildJsonObject {
            putJsonObject("identity") { put("id", run); put("kind", "series"); putJsonArray("ids") {} }
            put("provider_id", "fixture"); put("title", "Harbour Lights"); put("landscape", landscape)
        }, emptyList(), ShowBackgrounds)
        learn(background)
        assertEquals(background, ShowBackgrounds[run])
        learn(poster)
        assertEquals(background, ShowBackgrounds[run])
    }

    private companion object { val runs = AtomicInteger() }
}
