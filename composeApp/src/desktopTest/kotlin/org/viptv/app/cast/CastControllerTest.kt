package org.viptv.app.cast

import org.viptv.app.RecordedList

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.ServerIdentity
import org.viptv.app.player.PlaybackInput
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.*

private fun card(id: String, title: String = id) = Card(MediaIdentity(id, "channel", emptyList()), provider_id = "iptv", title = title, badges = emptyList())
private fun source(id: String) = SourceCandidate(id = "source-$id", provider_id = "iptv", label = id)

@OptIn(ExperimentalCoroutinesApi::class)
class CastControllerTest {
    private val device = CastDevice("Living Room TV")

    private class FakeSender : CastSender {
        override val link = MutableStateFlow<CastLink>(CastLink.Available)
        override val events = MutableSharedFlow<CastEvent>(extraBufferCapacity = 16)
        val loads = RecordedList<CastLoad>()
        val calls = RecordedList<String>()
        override fun choose() { calls += "choose" }
        override suspend fun load(load: CastLoad) { loads += load }
        override fun send(message: JsonObject) { calls += "send:${message["type"]?.jsonPrimitive?.content}" }
        override fun play() { calls += "play" }
        override fun pause() { calls += "pause" }
        override fun seek(positionMillis: Long) { calls += "seek:$positionMillis" }
        override fun volume(level: Float) { calls += "volume:$level" }
        override fun mute(muted: Boolean) { calls += "mute:$muted" }
        override fun tracks(active: List<Long>) { calls += "tracks:$active" }
        override fun unload() { calls += "unload" }
        override fun end() { calls += "end" }
        override fun leave() { calls += "leave" }
        override fun reconnect() { calls += "reconnect" }
    }

    private class FakeHost : CastHost {
        override var profileId = "adult"
        override var server: ServerIdentity? = ServerIdentity("home.example", "home")
        override val senderName = "Pixel 9"
        val admitted = RecordedList<String>()
        val released = RecordedList<String>()
        val clients = RecordedList<JsonObject>()
        val played = RecordedList<Pair<CastTarget, Long?>>()
        val started = RecordedList<CastTarget>()
        val chosen = RecordedList<CastTarget>()
        var refuse: Exception? = null
        var sources: (CastTarget) -> SourceCandidate? = { source(it.channelId ?: it.card.identity.id) }
        override suspend fun admit(target: CastTarget, source: SourceCandidate, client: JsonObject, positionMillis: Long?, defaultReceiver: Boolean): CastLease {
            refuse?.let { throw it }
            val id = "lease-${target.channelId ?: target.card.identity.id}-${admitted.size}"
            admitted += id
            clients += client
            val data = buildJsonObject { put("playback_id", id); put("cast_token", "token-$id"); target.channelId?.let { put("channel", it) } }
            return CastLease(PlaybackInput(id, "https://gateway.test/media/v/$id/index.m3u8", live = target.live), data) { released += id }
        }
        override suspend fun channelSource(target: CastTarget) = sources(target)
        override fun chooseSource(target: CastTarget) { chosen += target }
        override fun playHere(target: CastTarget, positionMillis: Long?) { played += target to positionMillis }
        override fun started(target: CastTarget) { started += target }
        override fun refusal(error: Exception): String? = (error as? RemoteFailure)?.takeIf { it.status in 400..499 }?.message
    }

    private fun channel(number: Int) = CastTarget(card("ch$number", "Channel $number"), channelId = "ch$number", number = "$number")
    private val channels = (101..104).map(::channel)
    private val movie = CastTarget(card("movie", "Arrival").copy(identity = MediaIdentity("movie", "movie", emptyList())), source = source("movie"))

    private fun TestScope.connected(host: FakeHost = FakeHost()): Triple<CastController, FakeSender, FakeHost> {
        val sender = FakeSender()
        val controller = CastController(backgroundScope, host)
        controller.attach(sender)
        runCurrent()
        sender.link.value = CastLink.Connected(device)
        runCurrent()
        sender.events.tryEmit(CastEvent.Facts(buildJsonObject {
            put("kind", "cast_receiver")
            putJsonArray("video") { addJsonObject { put("codec", "h264"); put("max_height", 1080) }; addJsonObject { put("codec", "hevc"); put("max_height", 2160); put("ten_bit", true) } }
        }))
        runCurrent()
        return Triple(controller, sender, host)
    }

    @Test
    fun noReceiverAppIdKeepsTheButtonHidden() = runTest {
        val controller = CastController(backgroundScope, FakeHost())
        controller.attach(NoCastSender)
        runCurrent()
        assertFalse(controller.state.value.available)
        assertFalse(controller.cast(channel(101)))
    }

    @Test
    fun castingALiveChannelAdmitsWithReceiverFactsAndLoadsTheGatewayUrl() = runTest {
        val (controller, sender, host) = connected()
        assertContains(sender.calls, "send:hello")
        assertTrue(controller.cast(channels[0], channels = channels))
        assertEquals(CastPhase.Preparing, controller.state.value.session?.phase)
        assertTrue(controller.state.value.expanded)
        assertEquals("Preparing on TV", controller.state.value.session?.castingLine)
        runCurrent()
        val client = host.clients.single()
        assertEquals("cast_receiver", client["kind"]?.jsonPrimitive?.content)
        assertNull(client["platform"])
        assertNull(client["can_play_direct"])
        assertEquals(listOf("h264", "hevc"), client["video"]?.jsonArray?.map { it.jsonObject["codec"]!!.jsonPrimitive.content })
        val load = sender.loads.single()
        assertTrue(load.live)
        assertEquals("https://gateway.test/media/v/lease-ch101-0/index.m3u8", load.url)
        assertEquals("lease-ch101-0", load.customData["playback_id"]?.jsonPrimitive?.content)
        assertEquals("token-lease-ch101-0", load.customData["cast_token"]?.jsonPrimitive?.content)
        assertEquals("ch101", load.customData["channel"]?.jsonPrimitive?.content)
        assertEquals("ch101", controller.state.value.onTvChannel)
        sender.events.emit(CastEvent.FirstFrame("lease-ch101-0"))
        runCurrent()
        assertEquals(CastPhase.Playing, controller.state.value.session?.phase)
        assertEquals("Casting to Living Room TV", controller.state.value.session?.castingLine)
        assertEquals(listOf("ch101" to "source-ch101"), host.started.map { it.channelId to it.source?.id })
    }

    @Test
    fun channelPressesWithin600msCoalesceIntoOneAdmissionForTheLastChannel() = runTest {
        val (controller, sender, host) = connected()
        controller.cast(channels[0], channels = channels)
        runCurrent()
        controller.channelUp()
        assertEquals("102 · Channel 102", controller.state.value.session?.target?.heading)
        advanceTimeBy(200); controller.channelUp()
        assertEquals("ch103", controller.state.value.session?.target?.channelId)
        advanceTimeBy(200); controller.channelUp()
        assertEquals("ch104", controller.state.value.session?.target?.channelId)
        advanceTimeBy(599); runCurrent()
        assertEquals(listOf("lease-ch101-0"), host.admitted)
        advanceTimeBy(2); runCurrent()
        assertEquals(listOf("lease-ch101-0", "lease-ch104-1"), host.admitted)
        assertEquals("source-ch104", controller.state.value.session?.target?.source?.id)
        assertEquals(listOf("ch101", "ch104"), sender.loads.map { it.customData["channel"]?.jsonPrimitive?.content })
        runCurrent()
        assertEquals(listOf("lease-ch101-0"), host.released)
    }

    @Test
    fun channelStepsWrapAtBothEnds() = runTest {
        val (controller, _, _) = connected()
        controller.cast(channels[0], channels = channels)
        controller.channelDown()
        assertEquals("ch104", controller.state.value.session?.target?.channelId)
        controller.channelUp()
        assertEquals("ch101", controller.state.value.session?.target?.channelId)
    }

    @Test
    fun aChannelThatNeedsASourcePickOpensThePickerOnThePhone() = runTest {
        val host = FakeHost().apply { sources = { if (it.channelId == "ch102") null else source(it.channelId!!) } }
        val (controller, _, _) = connected(host)
        controller.cast(channels[0], channels = channels)
        runCurrent()
        controller.channelUp()
        advanceTimeBy(601); runCurrent()
        assertEquals(listOf("ch102"), host.chosen.map { it.channelId })
        assertEquals(1, host.admitted.size)
    }

    @Test
    fun aFailedChannelKeepsTheControllerOnItWithTryAgain() = runTest {
        val host = FakeHost()
        val (controller, sender, _) = connected(host)
        controller.cast(channels[0], channels = channels)
        runCurrent()
        sender.events.emit(CastEvent.LoadFailed("lease-ch101-0"))
        runCurrent()
        assertEquals(CastPhase.ChannelFailed, controller.state.value.session?.phase)
        assertEquals("Channel 101 didn't start on Living Room TV.", controller.state.value.session?.failure)
        controller.retry()
        runCurrent()
        assertEquals(2, host.admitted.size)
    }

    @Test
    fun aRefusedLeaseShowsThePlaybackErrorOnTheController() = runTest {
        val host = FakeHost().apply { refuse = RemoteFailure(429, "You're already watching on 2 devices.") }
        val (controller, sender, _) = connected(host)
        controller.cast(movie)
        runCurrent()
        assertEquals(CastPhase.Refused("You're already watching on 2 devices."), controller.state.value.session?.phase)
        assertTrue(sender.loads.isEmpty())
    }

    @Test
    fun disconnectOffersPlayHereAtTheReceiversLastPosition() = runTest {
        val (controller, sender, host) = connected()
        controller.cast(movie, positionMillis = 60_000)
        runCurrent()
        sender.events.emit(CastEvent.Status(positionMillis = 2_470_000, durationMillis = 6_960_000, playing = true, volume = 0.6f, muted = false))
        runCurrent()
        sender.link.value = CastLink.Available
        runCurrent()
        val session = assertNotNull(controller.state.value.session)
        assertEquals(CastPhase.Disconnected, session.phase)
        assertEquals("Disconnected from Living Room TV", session.castingLine)
        controller.playHere()
        assertEquals(listOf<Pair<CastTarget, Long?>>(movie to 2_470_000L), host.played)
        assertNull(controller.state.value.session)
        runCurrent()
        assertEquals(listOf("lease-movie-0"), host.released)
    }

    @Test
    fun disconnectedBarGoesAwayAfter30SecondsWithoutAChoice() = runTest {
        val (controller, sender, host) = connected()
        controller.cast(channels[0], channels = channels)
        runCurrent()
        sender.events.emit(CastEvent.Lost(otherSender = true))
        runCurrent()
        assertEquals("Living Room TV is playing from another device", controller.state.value.notice)
        advanceTimeBy(29_999); runCurrent()
        assertNotNull(controller.state.value.session)
        advanceTimeBy(2); runCurrent()
        assertNull(controller.state.value.session)
        assertEquals(listOf("lease-ch101-0"), host.released)
    }

    @Test
    fun liveChannelPlayHereOpensAtTheLiveEdge() = runTest {
        val (controller, sender, host) = connected()
        controller.cast(channels[1], channels = channels)
        runCurrent()
        sender.events.emit(CastEvent.Status(positionMillis = 99_000, durationMillis = null, playing = true, volume = null, muted = null))
        runCurrent()
        controller.playHere()
        assertEquals(listOf(Triple("ch102", "source-ch102", null as Long?)), host.played.map { (target, position) -> Triple(target.channelId, target.source?.id, position) })
        assertContains(sender.calls, "send:release")
    }

    @Test
    fun anotherProfilesLeaseShowsTakeOverAndLeave() = runTest {
        val (controller, sender, host) = connected()
        controller.cast(channels[0], channels = channels)
        runCurrent()
        sender.events.emit(CastEvent.PlayingFor("other-lease", "kids", "Kids", "Bluey"))
        runCurrent()
        val session = assertNotNull(controller.state.value.session)
        assertEquals(CastPhase.OtherProfile("Kids", "Bluey"), session.phase)
        assertEquals("Living Room TV is playing for Kids", session.castingLine)
        assertNull(controller.state.value.onTvChannel)
        controller.takeOver()
        runCurrent()
        assertEquals("ch101", controller.state.value.session?.target?.channelId)
        assertEquals(2, host.admitted.size)
        sender.events.emit(CastEvent.PlayingFor("other-lease", "kids", "Kids", "Bluey"))
        runCurrent()
        controller.leave()
        assertNull(controller.state.value.session)
        assertContains(sender.calls, "leave")
    }

    @Test
    fun ownProfileOnTheReceiverIsNotAMismatch() = runTest {
        val (controller, sender, _) = connected()
        controller.cast(channels[0], channels = channels)
        runCurrent()
        for (server in listOf(ServerIdentity("home.example", "home"), ServerIdentity("moved.example", "home"), ServerIdentity("home.example"))) {
            sender.events.emit(CastEvent.PlayingFor("other-lease", "adult", "Adult", "Channel 101", server = server))
            runCurrent()
            assertEquals(CastPhase.Preparing, controller.state.value.session?.phase, "$server")
        }
    }

    @Test
    fun theSameProfileNumberOnAnotherServerIsAnotherProfile() = runTest {
        for (server in listOf(ServerIdentity("away.example", "away"), ServerIdentity("home.example", "away"), ServerIdentity("away.example"), null)) {
            val (controller, sender, host) = connected()
            sender.events.emit(CastEvent.PlayingFor("other-lease", "adult", "Emma", "Harbour Lights", server = server))
            runCurrent()
            val session = assertNotNull(controller.state.value.session, "$server")
            assertEquals(CastPhase.OtherProfile("Emma", "Harbour Lights"), session.phase, "$server")
            assertEquals("Living Room TV is playing for Emma", session.castingLine)
            assertTrue(controller.state.value.expanded)
            assertEquals(emptyList(), host.admitted)
        }
    }

    @Test
    fun takeOverCastsOnlyWhatThisServerAndProfileCastLast() = runTest {
        val home = ServerIdentity("home.example", "home")
        val away = ServerIdentity("away.example", "away")
        for ((server, profile, casts) in listOf(Triple(away, "adult", false), Triple(home, "kids", false), Triple(home.copy(address = "moved.example"), "adult", true))) {
            val (controller, sender, host) = connected()
            controller.cast(movie)
            runCurrent()
            controller.stop()
            runCurrent()
            host.server = server
            host.profileId = profile
            sender.events.emit(CastEvent.PlayingFor("other-lease", "guest", "Guest", "Harbour Lights", server = server))
            runCurrent()
            assertIs<CastPhase.OtherProfile>(controller.state.value.session?.phase)
            controller.takeOver()
            runCurrent()
            assertEquals(if (casts) 2 else 1, host.admitted.size, "$server $profile")
            assertEquals(movie.takeIf { casts }, controller.state.value.session?.target, "$server $profile")
            assertEquals(!casts, "unload" in sender.calls, "$server $profile")
        }
    }

    @Test
    fun stopEndsTheSessionAndReleasesTheLease() = runTest {
        val (controller, sender, host) = connected()
        controller.cast(channels[0], channels = channels)
        runCurrent()
        controller.stop()
        runCurrent()
        assertNull(controller.state.value.session)
        assertFalse(controller.state.value.expanded)
        assertContains(sender.calls, "end")
        assertEquals(listOf("lease-ch101-0"), host.released)
    }

    @Test
    fun aSkipForwardOnTheReceiverNeverGoesBack() = runTest {
        val (controller, sender, _) = connected()
        controller.cast(movie, positionMillis = 60_000)
        runCurrent()
        sender.events.emit(CastEvent.Status(positionMillis = 620_000, durationMillis = 600_000, playing = true, volume = 0.5f, muted = false, tracks = emptyList()))
        runCurrent()
        controller.seekBy(10_000)
        assertEquals(620_000, controller.state.value.session?.positionMillis)
        controller.seekBy(-10_000)
        assertEquals(610_000, controller.state.value.session?.positionMillis)
    }

    @Test
    fun vodControlsAnswerInTheSameFrame() = runTest {
        val (controller, sender, _) = connected()
        controller.cast(movie, positionMillis = 60_000)
        runCurrent()
        sender.events.emit(CastEvent.Status(positionMillis = 60_000, durationMillis = 600_000, playing = true, volume = 0.5f, muted = false,
            tracks = listOf(CastTrack(1, "English", text = true), CastTrack(2, "English (PGS)", text = true, image = true), CastTrack(3, "Spanish", text = true))))
        sender.events.emit(CastEvent.FirstFrame(null))
        runCurrent()
        controller.togglePlaying()
        assertFalse(controller.state.value.session!!.playing)
        controller.seekBy(10_000)
        assertEquals(70_000, controller.state.value.session?.positionMillis)
        controller.seekBy(-100_000)
        assertEquals(0, controller.state.value.session?.positionMillis)
        controller.volume(0.8f)
        assertEquals(0.8f, controller.state.value.session?.volume)
        controller.toggleMuted()
        assertTrue(controller.state.value.session!!.muted)
        controller.selectTrack(CastTrack(2, "English (PGS)", text = true, image = true))
        assertTrue(controller.state.value.session!!.tracks.none { it.active })
        controller.selectTrack(CastTrack(3, "Spanish", text = true))
        assertEquals(listOf(3L), controller.state.value.session!!.tracks.filter { it.active }.map { it.id })
        assertEquals(listOf("pause", "seek:70000", "seek:0", "volume:0.8", "mute:true", "tracks:[3]"), sender.calls.drop(1))
    }

    @Test
    fun reconnectCastsTheSameMediaAgain() = runTest {
        val (controller, sender, host) = connected()
        controller.cast(channels[2], channels = channels)
        runCurrent()
        sender.link.value = CastLink.Available
        runCurrent()
        controller.reconnect()
        assertContains(sender.calls, "reconnect")
        sender.link.value = CastLink.Connecting(device); runCurrent()
        sender.link.value = CastLink.Connected(device); runCurrent()
        sender.events.emit(CastEvent.Facts(buildJsonObject { })); runCurrent()
        assertEquals(listOf("lease-ch103-0", "lease-ch103-1"), host.admitted)
        assertEquals(CastPhase.Preparing, controller.state.value.session?.phase)
    }

    @Test
    fun stopCastingFromTheSystemPickerEndsWithoutADisconnectedState() = runTest {
        val (controller, sender, host) = connected()
        controller.cast(channels[0], channels = channels)
        runCurrent()
        sender.events.emit(CastEvent.Ended)
        sender.link.value = CastLink.Available
        runCurrent()
        assertNull(controller.state.value.session)
        assertEquals(listOf("lease-ch101-0"), host.released)
    }

    @Test
    fun notificationChannelButtonsStepLiveAndSeekVod() = runTest {
        val (controller, sender, host) = connected()
        controller.cast(channels[0], channels = channels)
        runCurrent()
        sender.events.emit(CastEvent.ChannelStep(1))
        runCurrent()
        assertEquals("ch102", controller.state.value.session?.target?.channelId)
        advanceTimeBy(601); runCurrent()
        assertEquals(2, host.admitted.size)
        controller.cast(movie, positionMillis = 30_000)
        runCurrent()
        sender.events.emit(CastEvent.ChannelStep(-1))
        runCurrent()
        assertEquals(20_000, controller.state.value.session?.positionMillis)
    }

    @Test
    fun receiverMessagesMapToEvents() {
        assertEquals(CastEvent.FirstFrame("p1"), castMessage("""{"type":"state","playback_id":"p1","state":"playing"}"""))
        assertEquals(CastEvent.LoadFailed("p1"), castMessage("""{"type":"state","playback_id":"p1","state":"failed"}"""))
        assertEquals(CastEvent.PlayingFor("p9", "kids", "Kids", "Bluey"),
            castMessage("""{"type":"state","playback_id":"p9","state":"playing","profile_id":"kids","profile_name":"Kids","title":"Bluey"}"""))
        assertEquals(CastEvent.PlayingFor("p9", "kids", "Kids", "Bluey", playing = false),
            castMessage("""{"type":"state","playback_id":"p9","state":"opening","profile_id":"kids","profile_name":"Kids","title":"Bluey"}"""))
        val named = """{"type":"state","playback_id":"p9","state":"playing","profile_id":"1","profile_name":"Emma","title":"Bluey","server":"""
        fun server(json: String) = assertIs<CastEvent.PlayingFor>(castMessage("$named$json}")).server
        assertEquals(ServerIdentity("home.example", "home"), server("""{"address":"home.example","id":"home"}"""))
        assertEquals(ServerIdentity("home.example"), server("""{"address":"home.example","later":true}"""))
        for (unknown in listOf("null", "\"home.example\"", "{}", """{"id":"home"}""")) assertNull(server(unknown), unknown)
        assertNull(castMessage("""{"type":"state","state":"idle"}"""))
        assertEquals(CastEvent.LeaseLost("p1", "gateway_encoder_capacity"), castMessage("""{"type":"lease_lost","playback_id":"p1","error_code":"gateway_encoder_capacity"}"""))
        val facts = assertIs<CastEvent.Facts>(castMessage("""{"type":"facts","facts":{"kind":"cast_receiver","audio_codecs":["aac"]}}"""))
        assertEquals("aac", facts.client["audio_codecs"]?.jsonArray?.single()?.jsonPrimitive?.content)
        assertNull(castMessage("not json"))
        assertNull(castMessage("""{"type":"unknown"}"""))
        assertEquals("""{"type":"hello","device":"Pixel 9"}""", castHello("Pixel 9").toString())
        assertEquals("""{"type":"release","playback_id":"p1"}""", castRelease("p1").toString())
    }

    @Test
    fun encoderCapacityShowsThisSourceCantPlay() = runTest {
        val host = FakeHost().apply { refuse = RemoteFailure(503, "busy", code = "gateway_encoder_capacity") }
        val (controller, _, _) = connected(host)
        controller.cast(channels[0], channels = channels)
        runCurrent()
        assertEquals(CastPhase.Unplayable, controller.state.value.session?.phase)
        assertEquals("This source can't play on Living Room TV.", controller.state.value.session?.failure)
    }

    @Test
    fun aLostReceiverLeaseFailsTheChannelAndReleasesIt() = runTest {
        val (controller, sender, host) = connected()
        controller.cast(channels[0], channels = channels)
        runCurrent()
        sender.events.emit(CastEvent.LeaseLost("lease-ch101-0", "playback_limit"))
        runCurrent()
        assertEquals(CastPhase.ChannelFailed, controller.state.value.session?.phase)
        assertEquals(listOf("lease-ch101-0"), host.released)
        sender.events.emit(CastEvent.LeaseLost("stale", "gateway_encoder_capacity"))
        runCurrent()
        assertEquals(CastPhase.ChannelFailed, controller.state.value.session?.phase)
    }

    @Test
    fun playHereAsksTheReceiverToReleaseItsLease() = runTest {
        val (controller, sender, _) = connected()
        controller.cast(movie, positionMillis = 5_000)
        runCurrent()
        controller.playHere()
        assertContains(sender.calls, "send:release")
    }

    @Test
    fun theOwnLeasesPlayingStateWithAProfileCountsAsTheFirstFrame() = runTest {
        val (controller, sender, host) = connected()
        controller.cast(channels[0], channels = channels)
        runCurrent()
        sender.events.emit(CastEvent.PlayingFor("lease-ch101-0", "kids", "Kids", "Channel 101", playing = false))
        runCurrent()
        assertEquals(CastPhase.Preparing, controller.state.value.session?.phase)
        sender.events.emit(CastEvent.PlayingFor("lease-ch101-0", "kids", "Kids", "Channel 101"))
        runCurrent()
        assertEquals(CastPhase.Playing, controller.state.value.session?.phase)
        assertEquals(1, host.started.size)
    }
}
