package org.viptv.app

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import java.io.File
import kotlin.test.*

class CreditsCompletionTest {
    private object NoOwner : LifecycleOwner {
        override val lifecycle: Lifecycle get() = error("The observer never reads its owner")
    }

    private data class Report(val positionMillis: Long, val durationMillis: Long, val ended: Boolean)

    private val engineCompletionPercent: Long by lazy {
        val source = File("../native/core/crates/viptv-engine/src/playback.rs")
        assertTrue(source.isFile, "native/core submodule not checked out: ${source.absolutePath}")
        val match = Regex("""pub const COMPLETION_PERCENT: u64 = (\d+);""").find(source.readText())
        assertNotNull(match, "viptv-engine no longer defines COMPLETION_PERCENT")
        match.groupValues[1].toLong()
    }

    private fun Report.completesOnTheServer(): Boolean =
        ended || (durationMillis > 0 && positionMillis > 0 && positionMillis * 100 >= durationMillis * engineCompletionPercent)

    private val episode = Card(
        MediaIdentity("tt13593022:1:11", "series", emptyList(), episode = EpisodeCoordinates(order = "aired", season = 1, episode = 11)),
        provider_id = "stremio", title = "City of Dead Ends", badges = emptyList(),
        parent_identity = MediaIdentity("tt13593022", "series", emptyList()),
    )

    private fun exit(name: String, credits: PlayerFact.Progress, leave: suspend ApplicationController.(PlaybackInput) -> Unit): Report = runBlocking {
        val reports = EngineRequests<Report>()
        val client = HttpClient(MockEngine { request ->
            if (request.url.encodedPath == "/api/profiles/profile/progress") {
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val record = body.getValue("record").jsonObject
                reports += Report(record.getValue("position_millis").jsonPrimitive.long, record.getValue("duration_millis").jsonPrimitive.long,
                    body.getValue("ended").jsonPrimitive.boolean)
            }
            respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", client = client, browserMode = false)
        val controller = ApplicationController(this)
        val input = PlaybackInput("attempt", "https://media.example/episode.mkv", profileId = "profile")
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Player, playback = input, sourceTitle = episode)
        controller.lastProgress = credits
        try {
            controller.leave(input)
            controller.progressJob?.join()
            assertTrue(reports.isNotEmpty(), "$name sent no final report")
            reports.last()
        } finally { remote.close() }
    }

    private val inCredits = PlayerFact.Progress(1_329_000, 1_421_000)

    private val exits: List<Pair<String, suspend ApplicationController.(PlaybackInput) -> Unit>> = listOf(
        "end of stream" to { input -> observePlaybackFor(input, PlayerFact.Status("Ended")) },
        "Back near the end" to { saveLeavingProgress() },
        "autoplay or Next to the next episode" to { saveLeavingProgress(acceptedNext = true) },
        "app backgrounded or TV Home" to { foregroundObserver().onStateChanged(NoOwner, Lifecycle.Event.ON_STOP) },
        "player suspended" to { suspendPlayback() },
        "paused in the credits" to { pausePlayback() },
    )

    @Test fun clientWatchedRuleIsTheEnginesCompletionRule() {
        assertEquals(engineCompletionPercent, FINISHED_PROGRESS_PERCENT)
        assertEquals(engineCompletionPercent / 100.0, FINISHED_PROGRESS_FRACTION)
    }

    @Test fun everyExitInTheEndCreditsReportsACompletion() {
        for ((name, leave) in exits) {
            val report = exit(name, inCredits, leave)
            assertTrue(report.completesOnTheServer(), "$name reported $report, which the server keeps in progress")
            assertEquals(PlaybackProgressState.Finished, playbackProgressState(report.positionMillis, report.durationMillis, ended = report.ended),
                "$name: the client's own reflection disagrees with the server")
        }
    }

    @Test fun anExitBeforeTheCreditsStaysInProgress() {
        val early = PlayerFact.Progress(1_200_000, 1_421_000)
        for ((name, leave) in exits.filter { it.first != "end of stream" && it.first != "autoplay or Next to the next episode" }) {
            val report = exit(name, early, leave)
            assertFalse(report.completesOnTheServer(), "$name reported $report as finished before the credits")
            assertIs<PlaybackProgressState.Resume>(playbackProgressState(report.positionMillis, report.durationMillis, ended = report.ended))
        }
    }

    @Test fun surfacesReadTheSameRule() {
        val credits = episode.copy(progress = 1_329.0 / 1_421.0)
        val early = episode.copy(progress = 1_200.0 / 1_421.0)
        assertEquals(CardWatchState.Watched, credits.watchState())
        assertEquals(CardWatchState.InProgress, early.watchState())
    }
}
