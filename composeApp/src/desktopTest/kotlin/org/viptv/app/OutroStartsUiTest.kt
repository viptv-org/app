package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import io.ktor.client.engine.mock.*
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Rule
import org.viptv.app.connection.*
import org.viptv.app.features.player.*
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.player.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import java.io.File
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@TestTimeout(180)
class OutroStartsUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private enum class Sign { UpNext, SkipCredits, SkippedCredits, EndPanel, NextEpisodePlays }

    private data class Seen(val afterOneSecond: Set<Sign>, val fiveSecondsLater: Set<Sign>, val skippedTo: List<Long>, val nextEpisodeAfterSeconds: Long?)

    private data class Outro(val endMillis: Long, val openEnded: Boolean = false) {
        val wire get() = """{"segments":[{"kind":"credits","start_ms":$OUTRO,"end_ms":$endMillis${if (openEnded) ""","open_ended":true""" else ""}}]}"""
    }

    private val surfaces = listOf(Surfaces.phone, Surfaces.tv, Surfaces.desktop1280, Surfaces.web)
    private val toTheEnd = Outro(LENGTH)
    private val pastTheEnd = Outro(OUTRO + 600_000)
    private val upNext = Seen(setOf(Sign.UpNext), setOf(Sign.NextEpisodePlays), emptyList(), 3)
    private val finale = Seen(setOf(Sign.EndPanel), setOf(Sign.EndPanel), listOf(LENGTH), null)

    private val origin = MetadataOrigin("stremio", "addon:7", "a".repeat(32))
    private val show = MediaIdentity("made-up-show", "series", emptyList())
    private fun episode(number: Long) = Card(MediaIdentity("made-up-show:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        metadata = CardMetadata(runtime_minutes = 24), provider_id = "addon:7", title = "Episode $number", badges = emptyList(),
        parent_identity = show, metadata_origin = origin)

    @Test fun anOutroToTheEndOpensUpNext() = case("to the end", toTheEnd) { upNext }

    @Test fun anOutroThatEndsPastTheFileOpensUpNext() = case("past the end", pastTheEnd) { upNext }

    @Test fun anOutroTwelveSecondsBeforeTheEndSkipsToTheScene() = case("12 s before the end", Outro(LENGTH - 12_000)) {
        Seen(setOf(Sign.SkippedCredits), emptySet(), listOf(LENGTH - 12_000), 15)
    }

    @Test fun anOutroTwentyEightSecondsBeforeTheEndSkipsToTheScene() = case("28 s before the end", Outro(LENGTH - 28_000)) {
        Seen(setOf(Sign.SkippedCredits), emptySet(), listOf(LENGTH - 28_000), 31)
    }

    @Test fun anOutroWithoutAnEndIsTheEndWhateverItsEstimateSays() =
        case("open ended, estimated short", Outro(LENGTH - 40_000, openEnded = true)) { upNext }

    @Test fun anOutroThatIsOnlyKnownAfterItStartedOpensUpNextThen() = case("known 2 s late", toTheEnd, outroAnswersAfter = LEAD + 2_000) {
        Seen(emptySet(), setOf(Sign.NextEpisodePlays), emptyList(), 5)
    }

    @Test fun theLastEpisodesOutroJumpsToTheEndPanel() = case("last episode, to the end", toTheEnd, next = false) { finale }

    @Test fun theLastEpisodesOutroPastTheFileJumpsToTheFilesEnd() = case("last episode, past the end", pastTheEnd, next = false) { finale }

    @Test fun theLastEpisodesOutroWithoutAnEndJumpsToTheFilesEnd() =
        case("last episode, open ended", Outro(LENGTH - 40_000, openEnded = true), next = false) { finale }

    @Test fun theLastEpisodesOutroThroughTheGatewayJumpsToTheEndPanel() =
        case("last episode, through the gateway", toTheEnd, next = false, gateway = true) {
            Seen(setOf(Sign.SkippedCredits), setOf(Sign.EndPanel), listOf(LENGTH), null)
        }

    @Test fun anOutroThatStartsWhileTheNextEpisodeLoadsOffersTheSkipThenUpNext() =
        case("next episode loading", toTheEnd, nextAnswersAfter = LEAD + 4_500) {
            Seen(setOf(Sign.SkipCredits), setOf(Sign.UpNext), emptyList(), 7)
        }

    @Test fun theLastEpisodesOutroWaitsForTheAnswerThatNothingFollows() =
        case("last episode, answer loading", toTheEnd, next = false, nextAnswersAfter = LEAD + 4_500) {
            Seen(setOf(Sign.SkipCredits), setOf(Sign.EndPanel), listOf(LENGTH), null)
        }

    @Test fun anOutroInAFileOfUnknownLengthOpensUpNext() = case("length unknown", pastTheEnd, lengthKnownAt = OUTRO + 2_000) { upNext }

    @Test fun theLastEpisodesOutroWaitsForTheFilesLength() =
        case("last episode, length unknown", pastTheEnd, next = false, lengthKnownAt = OUTRO + 4_000) {
            Seen(setOf(Sign.SkipCredits), setOf(Sign.EndPanel), listOf(LENGTH), null)
        }

    @Test fun anOutroFarPastALengthThatIsTooShortOpensUpNext() = case("header too short", toTheEnd, headerMillis = 600_000) { upNext }

    @Test fun theLastEpisodesOutroFarPastALengthThatIsTooShortOnlyOffersTheSkip() =
        case("last episode, header too short", toTheEnd, next = false, headerMillis = 600_000) {
            Seen(setOf(Sign.SkipCredits), setOf(Sign.SkipCredits), emptyList(), null)
        }

    @Test fun jumpingIntoAnOutroToTheEndOpensUpNext() = case("jump into it", toTheEnd, jump = true) { upNext }

    @Test fun jumpingIntoAnOutroBeforeASceneOffersTheSkip() = case("jump into it, 12 s before the end", Outro(LENGTH - 12_000), jump = true, waitForNext = false) {
        Seen(if (it.television) emptySet() else setOf(Sign.SkipCredits), setOf(Sign.SkipCredits), emptyList(), null)
    }

    @Test fun pressingSkipCreditsStopsAtTheFilesEnd() = everywhere(pastTheEnd, next = false) { watching ->
        watching.jump(forward = true)
        watching.until("the prompt") { watching.signs() == setOf(Sign.SkipCredits) }
        watching.press("Skip credits")
        watching.until("the end panel") { watching.signs() == setOf(Sign.EndPanel) }
        assertEquals(LENGTH, watching.player.seeks.last().positionMillis, "${watching.surface}")
    }

    @Test fun theFinishedWriteLeavesTheEpisodeOpenForUpNext() = everywhere(toTheEnd) { watching ->
        watching.toTheOutro()
        watching.play(1_000)
        assertTrue("PUT /api/profiles/1/progress ended" in watching.requests, "${watching.surface}: ${watching.requests}")
        assertEquals(setOf(Sign.UpNext), watching.signs(), "${watching.surface}")
        assertEquals("episode-1", watching.playback, "${watching.surface}")
        assertTrue(watching.requests.none { it.startsWith("DELETE") }, "${watching.surface}: ${watching.requests}")
        watching.until("the next episode") { watching.playback == "episode-2" }
    }

    @Test fun closingUpNextPlaysTheOutroAndTheEndOffersItAgain() = everywhere(Outro(LENGTH - 40_000, openEnded = true)) { watching ->
        watching.toTheOutro()
        watching.play(1_000)
        watching.closeUpNext()
        watching.play(5_000)
        assertEquals(setOf(Sign.SkipCredits), watching.signs(), "${watching.surface}")
        assertEquals("episode-1", watching.playback, "${watching.surface}")
        watching.press("Skip credits")
        watching.until("Up next at the end") { watching.signs() == setOf(Sign.UpNext) }
        assertEquals(LENGTH, watching.player.seeks.last().positionMillis, "${watching.surface}")
        watching.until("the next episode") { watching.playback == "episode-2" }
    }

    @Test fun seekingBackBeforeTheOutroOffersUpNextThereAgain() = everywhere(pastTheEnd) { watching ->
        watching.toTheOutro()
        watching.play(1_000)
        watching.closeUpNext()
        watching.play(1_000)
        watching.jump(forward = false)
        watching.play(1_000)
        assertEquals(emptySet(), watching.signs(), "${watching.surface}")
        watching.toTheOutro()
        watching.play(1_000)
        assertEquals(setOf(Sign.UpNext), watching.signs(), "${watching.surface}")
    }

    @Test fun pausingStopsTheCountdownForGood() = everywhere(pastTheEnd) { watching ->
        watching.toTheOutro()
        watching.play(1_000)
        for (paused in listOf(true, false)) {
            watching.clock.act { watching.controller.setPlaybackPaused(paused) }
            watching.play(5_000)
            assertEquals(setOf(Sign.UpNext), watching.signs(), "${watching.surface}, paused $paused")
            assertEquals("episode-1", watching.playback, "${watching.surface}, paused $paused")
        }
    }

    private fun case(name: String, outro: Outro, next: Boolean = true, nextAnswersAfter: Long = 0, lengthKnownAt: Long = 0,
        jump: Boolean = false, gateway: Boolean = false, waitForNext: Boolean = next, outroAnswersAfter: Long = 0,
        headerMillis: Long? = null, expected: (TestSurface) -> Seen) {
        val seen = surfaces.associate { surface ->
            surface.name to Watching(surface, outro, next, nextAnswersAfter, lengthKnownAt, gateway, outroAnswersAfter, headerMillis).use { it.seen(name, jump, waitForNext) }
        }
        assertEquals(surfaces.associate { it.name to expected(it) }, seen, name)
    }

    private fun everywhere(outro: Outro, next: Boolean = true, check: (Watching) -> Unit) =
        surfaces.forEach { surface -> Watching(surface, outro, next).use(check) }

    private inner class Watching(val surface: TestSurface, private val outro: Outro, private val next: Boolean = true,
        private val nextAnswersAfter: Long = 0, lengthKnownAt: Long = 0, gateway: Boolean = false, private val outroAnswersAfter: Long = 0,
        headerMillis: Long? = null) : AutoCloseable {
        val clock = ControllerClock()
        val requests = RecordedList<String>()
        val player = FilePlayer(lengthKnownAt, headerMillis)
        private val remote = RemoteConnection("https://watch.example", NoSession, clock.server { request -> answer(request) }, browserMode = false)
        val controller = ApplicationController(clock.scope, NoSession)
        val playback get() = controller.state.value.playback?.id
        private val captures = System.getenv("VIPTV_OUTRO_CAPTURE_DIR")?.let(::File)
        private val density = if (captures != null) surface.density else 1f
        private var back: (() -> Unit)? = null
        private var time = 0L
        private val scene: ImageComposeScene

        init {
            val sources = listOf("source-1", "source-2").map { SourceCandidate(it, "addon:1", "Made-up source", quality_height = 1080, delivery = "direct") }
            controller.connection = remote
            controller.capability = { DeviceCapability() }
            controller.nextSourcePreparer = NextSourcePreparer { _, _, _, _, _, _ ->
                PreparedNextSource(sources[1], RankedSources(sources.drop(1), SourceGroups.of(listOf("source-2"), "source-2"), bestMatchFullyMatches = true))
            }
            controller.leaseOpener = PlaybackLeaseOpener { connection, source, profile, _, position, _ ->
                if (position != null && position >= LENGTH) throw RemoteFailure(400, "Playback position is past the end of this source")
                val first = source.id == "source-1"
                RemotePlaybackLease(PlaybackInput(if (first) "episode-1" else "episode-2", "https://media.example/${source.id}.mp4",
                    positionMillis = position ?: if (first) OUTRO - LEAD else 0, durationMillis = headerMillis, profileId = profile), renewSeconds = 60, remote = connection, gateway = gateway)
            }
            controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "1", sourceTitle = episode(1), sources = sources,
                preferences = PreferencesSnapshot(1, ProfilePreferences(source_selection = "best")))
            clock.act { controller.playSource(sources.first()) }
            scene = uiScene((surface.widthDp * density).toInt(), (surface.heightDp * density).toInt(), Density(density)) {
                val state by controller.state.collectAsState()
                surface.Themed {
                    PlayerRoute(state, controller, surface.television, phone = surface.formFactor == FormFactor.Touch, browser = surface.browser,
                        backChanged = { back = it },
                        surface = { input, paused, _, modifier, observe, commands -> player.Picture(input, paused, modifier, observe, commands) })
                }
            }
        }

        private suspend fun MockRequestHandleScope.answer(request: HttpRequestData): HttpResponseData {
            val path = request.url.encodedPath
            val body = (request.body as? TextContent)?.text?.let { Json.parseToJsonElement(it) as? JsonObject }
            requests += "${request.method.value} $path" + if (body?.get("ended")?.jsonPrimitive?.booleanOrNull == true) " ended" else ""
            return when {
                path == "/api/playback/episode-1/segments" -> {
                    delay(outroAnswersAfter)
                    json(outro.wire)
                }
                path == "/api/playback/episode-2/segments" -> json("""{"segments":[]}""")
                path == "/api/profiles/1/continue/next" -> {
                    if (requests.count { it.endsWith("/continue/next") } == 1) delay(nextAnswersAfter)
                    val follows = next && "made-up-show:1:1" in body.toString()
                    json(Json.encodeToString(if (follows) NextEpisodeResult(ContinuationStatus.NEXT, episode(2)) else NextEpisodeResult(ContinuationStatus.CAUGHTUP)))
                }
                path == "/api/profiles/1/progress" || path.startsWith("/api/playback/") -> json("{}")
                path == "/api/streams" -> json("""{"id":"lookup","streams":[{"id":"source-2","source_addon_id":"addon:1","name":"Made-up source","quality_height":1080}],"done":true}""")
                path == "/api/profiles/1/source-ranking" ->
                    json("""{"streams":[{"id":"source-2"}],"best_match_ids":["source-2"],"best_match_id":"source-2","best_match_fully_matches":true,
                        "source_reuse_supported":true,"source_reuse_ids":["source-2"],"source_reuse_preferred":true,"source_reuse_fully_matches":true}""")
                else -> json("""{"error":"not in this fixture"}""", HttpStatusCode.NotFound)
            }
        }

        private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))

        fun play(millis: Long) = repeat((millis / STEP).toInt()) {
            clock.settle()
            scene.renderFrame(time)
            clock.pass(STEP.milliseconds)
            time += STEP * 1_000_000
        }

        fun until(what: String, reached: () -> Boolean) {
            var waited = 0L
            while (!reached()) {
                if (waited >= 60_000) fail("$surface: $what did not come: ${signs()}, at ${player.at}, seeks ${player.seeks}, ${controller.state.value.error}")
                play(STEP)
                waited += STEP
            }
        }

        fun toTheOutro() = until("the outro") { player.at >= OUTRO }

        fun seen(name: String, jump: Boolean, waitForNext: Boolean): Seen {
            if (jump) jump(forward = true) else toTheOutro()
            play(1_000)
            val first = signs()
            capture("$name-1s")
            play(5_000)
            val later = signs()
            capture("$name-6s")
            if (waitForNext) until("the next episode") { playback == "episode-2" }
            return Seen(first, later, player.seeks.filter { it.automatic }.map { it.positionMillis }, (player.outroMillis / 1_000).takeIf { waitForNext })
        }

        fun jump(forward: Boolean) {
            if (surface.television) {
                val key = if (forward) Key.MediaFastForward else Key.MediaRewind
                play(1_000)
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            } else {
                play(1_000)
                press(if (forward) "Forward 10 seconds" else "Back 10 seconds")
            }
        }

        fun closeUpNext() = if (surface.television) checkNotNull(back)() else press("Watch credits")

        fun press(label: String) {
            time = scene.clickWhenReady("$surface: $label", from = time / FRAME_NANOS + 1) {
                nodes().firstOrNull { label in labels(it) && it.config.contains(SemanticsActions.OnClick) }
            } * FRAME_NANOS
        }

        fun signs(): Set<Sign> {
            val shown = nodes().flatMap(::labels)
            return buildSet {
                if (playback == "episode-2") add(Sign.NextEpisodePlays)
                if (shown.any { it == "Up next" || it == PlayNextEpisodeLabel || it.startsWith("Next episode in ") }) add(Sign.UpNext)
                if ("Skip credits" in shown) add(Sign.SkipCredits)
                if ("Skipped credits" in shown) add(Sign.SkippedCredits)
                if (PlaybackEndReplayLabel in shown) add(Sign.EndPanel)
            }
        }

        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        private fun labels(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

        private fun capture(name: String) {
            val dir = File(captures ?: return, surface.name).apply { mkdirs() }
            scene.render(time).use { image -> image.encodeToData()!!.use { File(dir, "${name.replace(Regex("[^a-z0-9]+"), "-")}.png").writeBytes(it.bytes) } }
        }

        override fun close() {
            scene.close()
            controller.job?.cancel()
            clock.close()
            remote.close()
            assertTrue(player.seeks.all { it.positionMillis <= LENGTH }, "$surface seeks past the end: ${player.seeks}")
        }
    }

    private class FilePlayer(private val lengthKnownAt: Long, private val headerMillis: Long?) {
        val seeks = RecordedList<PlayerCommand.Seek>()
        var at by mutableLongStateOf(0L)
            private set
        var outroMillis = 0L
            private set
        private var ended = false

        @Composable fun Picture(input: PlaybackInput, paused: Boolean, modifier: Modifier, observe: (PlayerFact) -> Unit, commands: Flow<PlayerCommand>) {
            val report by rememberUpdatedState(observe)
            val held by rememberUpdatedState(paused)
            val opened by rememberUpdatedState(input)
            LaunchedEffect(commands) {
                commands.collect {
                    if (it !is PlayerCommand.Seek) return@collect
                    seeks += it
                    opened.remoteSeek?.let { reopen -> reopen(it.positionMillis); return@collect }
                    at = it.positionMillis.coerceIn(0, LENGTH)
                    ended = false
                }
            }
            LaunchedEffect(input) {
                at = input.positionMillis
                ended = false
                report(PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
                report(PlayerFact.Status("Playing"))
                var last = withFrameMillis { it }
                while (true) {
                    val now = withFrameMillis { it }
                    if (input.id == "episode-1" && at >= OUTRO) outroMillis += now - last
                    if (!held && !ended) at = (at + now - last).coerceAtMost(LENGTH)
                    last = now
                    report(if (headerMillis != null) input.mediaProgress(at, headerMillis) else PlayerFact.Progress(at, LENGTH.takeIf { at >= lengthKnownAt }))
                    if (at == LENGTH && !ended) {
                        ended = true
                        report(PlayerFact.Status("Ended"))
                    }
                }
            }
            Box(modifier.background(Color(0xFF14181D)).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
                Text(if (at in OUTRO until LENGTH) "Directed by\nThe Test Crew\n\nWritten by\nThe Fixture Room" else "", color = Color(0xFFB9C0C8),
                    fontSize = 20.sp, lineHeight = 28.sp, textAlign = TextAlign.Center)
            }
        }
    }

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private companion object {
        const val LENGTH = 1_420_000L
        const val OUTRO = 1_330_000L
        const val LEAD = 7_000L
        const val STEP = 100L
    }
}
