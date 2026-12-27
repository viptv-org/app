package org.viptv.app.cast

import org.viptv.app.RecordedList

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.viptv.app.connection.castReceiverAppId
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.castArtworkUrl
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CastDefaultReceiverTest {
    private val device = CastDevice("Living Room TV")

    private class Sender : CastSender {
        override val link = MutableStateFlow<CastLink>(CastLink.Available)
        override val events = MutableSharedFlow<CastEvent>(extraBufferCapacity = 16)
        val loads = RecordedList<CastLoad>()
        val sent = RecordedList<JsonObject>()
        var gate: CompletableDeferred<Unit>? = null
        override fun choose() {}
        override suspend fun load(load: CastLoad) { gate?.await(); loads += load }
        override fun send(message: JsonObject) { sent += message }
        override fun play() {}
        override fun pause() {}
        override fun seek(positionMillis: Long) {}
        override fun volume(level: Float) {}
        override fun mute(muted: Boolean) {}
        override fun tracks(active: List<Long>) {}
        override fun unload() {}
        override fun end() {}
        override fun leave() {}
        override fun reconnect() {}
    }

    private class Host : CastHost {
        override val profileId = "adult"
        override val server = null
        override val senderName = "Pixel 9"
        val clients = RecordedList<JsonObject>()
        val calls = RecordedList<String>()
        override suspend fun admit(target: CastTarget, source: SourceCandidate, client: JsonObject, positionMillis: Long?, defaultReceiver: Boolean): CastLease {
            clients += client
            val id = "lease-${target.channelId ?: target.card.identity.id}-${clients.size - 1}"
            val keepAlive = object : CastKeepAlive {
                override suspend fun renew() { calls += "renew:$id" }
                override suspend fun firstFrame() { calls += "first-frame:$id" }
                override suspend fun progress(positionMillis: Long, durationMillis: Long?, ended: Boolean) { calls += "progress:$id:$positionMillis:$ended" }
            }
            return CastLease(PlaybackInput(id, "https://gateway.test/media/v/$id/index.m3u8", mimeType = "application/x-mpegurl", live = target.live),
                buildJsonObject { put("cast_token", "tok") }, renewSeconds = 20, art = "https://viptv.test/api/cast/artwork/$id/logo?exp=1&sig=a",
                keepAlive = keepAlive) { calls += "release:$id" }
        }
        override suspend fun channelSource(target: CastTarget) = SourceCandidate("s-${target.channelId}", "iptv", "live")
        override fun chooseSource(target: CastTarget) {}
        override fun playHere(target: CastTarget, positionMillis: Long?) {}
        override fun started(target: CastTarget) { calls += "started" }
        override fun refusal(error: Exception): String? = null
    }

    private fun card(id: String, kind: String) = Card(MediaIdentity(id, kind, emptyList()), provider_id = "p", title = id, badges = emptyList())
    private fun channel(n: Int) = CastTarget(card("ch$n", "channel"), channelId = "ch$n", number = "$n")
    private val channels = (1..3).map(::channel)
    private val movie = CastTarget(card("movie", "movie"), SourceCandidate("s", "p", "1080p"))

    private fun TestScope.connected(): Triple<CastController, Sender, Host> {
        val host = Host()
        val sender = Sender()
        val controller = CastController(backgroundScope, host, progressMillis = 15_000)
        controller.attach(sender, defaultReceiver = true)
        runCurrent()
        sender.link.value = CastLink.Connected(device)
        runCurrent()
        return Triple(controller, sender, host)
    }

    @Test fun noAppIdFallsBackToTheDefaultMediaReceiver() {
        assertEquals(DEFAULT_MEDIA_RECEIVER, castReceiverAppId(buildJsonObject { put("app_id", JsonNull); put("receiver_path", "/cast/receiver/") }))
        assertEquals(DEFAULT_MEDIA_RECEIVER, castReceiverAppId(buildJsonObject { put("app_id", "not valid!") }))
        assertEquals("ABCD1234", castReceiverAppId(buildJsonObject { put("app_id", "ABCD1234") }))
        assertNull(castReceiverAppId(null))
        assertNull(castReceiverAppId(JsonNull))
    }

    @Test fun theDefaultReceiverGetsNoHelloAndThePhoneSuppliesConservativeFacts() = runTest {
        val (controller, sender, host) = connected()
        assertTrue(sender.sent.isEmpty())
        controller.cast(channels[0], channels = channels)
        runCurrent()
        val client = host.clients.single()
        assertEquals("cast_receiver", client["kind"]?.jsonPrimitive?.content)
        assertEquals(listOf("hls_fmp4", "mp4"), client["containers"]?.jsonArray?.map { it.jsonPrimitive.content })
        assertEquals(1080, client["video"]?.jsonArray?.single()?.jsonObject?.get("max_height")?.jsonPrimitive?.int)
        val load = sender.loads.single()
        assertTrue(load.defaultReceiver)
        assertTrue(load.live)
        assertTrue(load.customData.isEmpty())
        assertEquals("https://viptv.test/api/cast/artwork/lease-ch1-0/logo?exp=1&sig=a", load.art)
    }

    @Test fun thePhoneKeepsTheLeaseAliveAcknowledgesTheFirstFrameAndStopsOnStop() = runTest {
        val (controller, sender, host) = connected()
        controller.cast(channels[0], channels = channels)
        runCurrent()
        sender.events.emit(CastEvent.Status(positionMillis = 0, durationMillis = null, playing = true, volume = 1f, muted = false))
        runCurrent()
        assertEquals(CastPhase.Playing, controller.state.value.session?.phase)
        assertContains(host.calls, "first-frame:lease-ch1-0")
        assertContains(host.calls, "started")
        advanceTimeBy(60_001); runCurrent()
        assertEquals(3, host.calls.count { it == "renew:lease-ch1-0" })
        controller.stop()
        runCurrent()
        advanceTimeBy(60_000); runCurrent()
        assertEquals(3, host.calls.count { it.startsWith("renew") })
        assertContains(host.calls, "release:lease-ch1-0")
    }

    @Test fun aStatusFromThePreviousChannelIsNotTheNewChannelsFirstFrame() = runTest {
        val (controller, sender, host) = connected()
        controller.cast(channels[0], channels = channels)
        runCurrent()
        sender.events.emit(CastEvent.Status(positionMillis = 0, durationMillis = null, playing = true, volume = 1f, muted = false))
        runCurrent()
        sender.gate = CompletableDeferred()
        controller.channelUp()
        advanceTimeBy(601); runCurrent()
        sender.events.emit(CastEvent.Status(positionMillis = 5_000, durationMillis = null, playing = true, volume = 1f, muted = false))
        runCurrent()
        assertEquals(CastPhase.Preparing, controller.state.value.session?.phase)
        sender.gate!!.complete(Unit)
        runCurrent()
        assertContains(host.calls, "release:lease-ch1-0")
        sender.events.emit(CastEvent.Status(positionMillis = 0, durationMillis = null, playing = true, volume = 1f, muted = false))
        runCurrent()
        assertEquals(CastPhase.Playing, controller.state.value.session?.phase)
        assertContains(host.calls, "first-frame:lease-ch2-1")
        advanceTimeBy(20_001); runCurrent()
        assertContains(host.calls, "renew:lease-ch2-1")
        assertFalse("renew:lease-ch1-0" in host.calls)
    }

    @Test fun vodProgressIsWrittenFromTheReceiversStatus() = runTest {
        val (controller, sender, host) = connected()
        controller.cast(movie, positionMillis = 60_000)
        runCurrent()
        sender.events.emit(CastEvent.Status(positionMillis = 61_000, durationMillis = 6_000_000, playing = true, volume = 1f, muted = false))
        runCurrent()
        sender.events.emit(CastEvent.Status(positionMillis = 75_000, durationMillis = 6_000_000, playing = true, volume = 1f, muted = false))
        advanceTimeBy(15_001); runCurrent()
        assertContains(host.calls, "progress:lease-movie-0:75000:false")
        sender.events.emit(CastEvent.Status(positionMillis = 6_000_000, durationMillis = 6_000_000, playing = false, volume = 1f, muted = false))
        sender.events.emit(CastEvent.Finished)
        runCurrent()
        assertContains(host.calls, "progress:lease-movie-0:6000000:true")
        assertNull(controller.state.value.session)
    }

    @Test fun reattachingTheSameSenderNeverStacksCollectors() {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Unconfined)
        val controller = CastController(scope, Host())
        val sender = Sender()
        controller.attach(sender, defaultReceiver = true)
        val running = job.children.count { it.isActive }
        repeat(5) { controller.attach(sender, defaultReceiver = it % 2 == 0) }
        assertEquals(running, job.children.count { it.isActive })
        controller.attach(NoCastSender)
        assertEquals(0, job.children.count { it.isActive })
        job.cancel()
    }

    @Test fun artworkUrlsAreAbsoluteOnTheServerOrigin() {
        val artwork = buildJsonObject { put("logo", "/api/cast/artwork/x/logo?sig=a"); put("landscape", "/api/cast/artwork/x/landscape?sig=b"); put("poster", "https://cdn.example/p.jpg") }
        assertEquals("https://viptv.test/api/cast/artwork/x/logo?sig=a", castArtworkUrl(artwork, "https://viptv.test/", live = true))
        assertEquals("https://viptv.test/api/cast/artwork/x/landscape?sig=b", castArtworkUrl(artwork, "https://viptv.test", live = false))
        assertNull(castArtworkUrl(buildJsonObject { put("poster", "//cdn.example/p.jpg") }, "https://viptv.test", live = false))
        assertNull(castArtworkUrl(null, "https://viptv.test", live = true))
    }
}
