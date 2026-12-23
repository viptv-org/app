package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.viptv.app.features.remote.RemoteApp
import org.viptv.app.features.remote.RemoteAppPayload
import org.viptv.app.features.remote.TvRemoteController
import org.viptv.app.features.remote.VizioRemoteEngine
import org.viptv.app.features.remote.remoteSwipeKey
import org.viptv.engine.wire.VizioControllerOutput
import org.viptv.engine.wire.VizioControllerOutputKind
import org.viptv.engine.wire.VizioFailure
import org.viptv.engine.wire.VizioFailureKind
import org.viptv.engine.wire.VizioRemoteKey
import kotlin.test.*

class TvRemoteControllerTest {

    private class FakeEngine : VizioRemoteEngine {
        val operations = RecordedList<Pair<String, JsonObject>>()
        val outputs = ArrayDeque<VizioControllerOutput>()
        var closedBy = 0

        override suspend fun run(operation: String, input: JsonObject): VizioControllerOutput {
            operations += operation to input
            return if (outputs.isEmpty()) complete() else outputs.removeFirst()
        }

        override fun close() { closedBy++ }
    }

    private val receiverUrl = "https://example.invalid/tv/?platform=vizio"
    private val ping = "pingAuth" to JsonObject(emptyMap())
    private val up = "key" to buildJsonObject { put("key", "UP") }
    private fun launchInput(appId: String) = "launchApp" to buildJsonObject {
        put("appId", appId)
        put("nameSpace", 4)
        put("message", receiverUrl)
    }
    private fun keyInput(name: String) = "key" to buildJsonObject { put("key", name) }

    @Test fun openingPingsAndComingOnlineEnablesKeys() = runTest {
        val engine = FakeEngine()
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        assertFalse(controller.online)
        controller.open(); advanceUntilIdle()
        assertTrue(controller.online)
        assertFalse(controller.checking)
        assertEquals(listOf(ping), engine.operations)
        assertTrue(controller.key(VizioRemoteKey.UP))
        advanceUntilIdle()
        assertEquals(listOf(ping, up), engine.operations)
        assertEquals(0, controller.pendingKeys)
    }

    @Test fun theEighthQueuedKeyIsAcceptedAndTheNinthIsDropped() = runTest {
        val engine = FakeEngine()
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        controller.open(); advanceUntilIdle()
        repeat(8) { assertTrue(controller.key(VizioRemoteKey.UP), "key $it accepted") }
        assertFalse(controller.key(VizioRemoteKey.DOWN), "the ninth tap must be dropped")
        assertEquals(8, controller.pendingKeys)
        advanceUntilIdle()
        assertEquals(0, controller.pendingKeys)
        assertEquals(8, engine.operations.count { it.first == "key" })
    }

    @Test fun closeDiscardsQueuedKeysAndReopeningNeverReplaysThem() = runTest {
        val engine = FakeEngine()
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        controller.open(); advanceUntilIdle()
        assertTrue(controller.key(VizioRemoteKey.UP))
        assertEquals(1, controller.pendingKeys)
        controller.close()
        assertEquals(0, controller.pendingKeys)
        assertFalse(controller.online)
        advanceUntilIdle()
        assertTrue(engine.operations.none { it.first == "key" }, "queued key must be discarded: ${engine.operations}")
        assertEquals(1, engine.closedBy)
        controller.open(); advanceUntilIdle()
        assertTrue(controller.online)
        assertEquals(listOf(ping, ping), engine.operations)
    }

    @Test fun aTransportFailureGoesOfflineAndaSkippedThirdOfTheBoundedQueueIsDropped() = runTest {
        val engine = FakeEngine().apply { outputs += error(VizioFailureKind.TRANSPORT) }
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        controller.open(); advanceUntilIdle()
        assertFalse(controller.online)
        assertFalse(controller.checking)
        assertFalse(controller.key(VizioRemoteKey.UP), "keys must be disabled while offline")
    }

    @Test fun aRejectedCommandIsNotAnOfflineTv() = runTest {
        val engine = FakeEngine()
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        controller.open(); advanceUntilIdle()
        assertTrue(controller.online)
        engine.outputs += error(VizioFailureKind.INVALIDPARAMETER)
        assertTrue(controller.key(VizioRemoteKey.UP))
        advanceUntilIdle()
        assertTrue(controller.online, "a rejected command alone is not an offline TV")
    }

    @Test fun launchOnTvTriesTheVizioOsWebviewFirstAndStopsWhenItIsAccepted() = runTest {
        val engine = FakeEngine()
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        controller.open(); advanceUntilIdle()
        controller.launchOnTv(); advanceUntilIdle()
        assertEquals(listOf(ping, launchInput("3001")), engine.operations)
        assertNull(controller.launchError)
        assertFalse(controller.launching)
    }

    @Test fun launchOnTvFallsBackToTheLegacyConjureAppWhenTheTvRefusesTheWebview() = runTest {
        val engine = FakeEngine().apply {
            outputs += complete()
            outputs += error(VizioFailureKind.INVALIDPARAMETER)
            outputs += complete()
        }
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        controller.open(); advanceUntilIdle()
        controller.launchOnTv(); advanceUntilIdle()
        assertEquals(listOf(ping, launchInput("3001"), launchInput("17")), engine.operations)
        assertNull(controller.launchError)
        assertTrue(controller.online)
    }

    @Test fun aRejectedLauncherNeverOfflinesTheTv() = runTest {
        val engine = FakeEngine().apply {
            outputs += complete()
            outputs += error(VizioFailureKind.HTTPSTATUS)
            outputs += complete()
        }
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        controller.open(); advanceUntilIdle()
        controller.launchOnTv(); advanceUntilIdle()
        assertTrue(controller.online)
        assertNull(controller.launchError)
    }

    @Test fun everyRefusedLauncherIsReportedInsteadOfDoingNothing() = runTest {
        val engine = FakeEngine().apply {
            outputs += complete()
            outputs += error(VizioFailureKind.INVALIDPARAMETER)
            outputs += error(VizioFailureKind.INVALIDPARAMETER)
        }
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        controller.open(); advanceUntilIdle()
        controller.launchOnTv(); advanceUntilIdle()
        assertEquals("The TV didn't open VIPTV. Try again.", controller.launchError)
        assertTrue(controller.online)
        assertFalse(controller.launching)
    }

    @Test fun aTransportFailureDuringLaunchGoesOffline() = runTest {
        val engine = FakeEngine().apply {
            outputs += complete()
            outputs += error(VizioFailureKind.TRANSPORT)
        }
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        controller.open(); advanceUntilIdle()
        controller.launchOnTv(); advanceUntilIdle()
        assertFalse(controller.online)
        assertNull(controller.launchError)
    }

    @Test fun anEmptyReceiverUrlIsNeverLaunched() = runTest {
        val engine = FakeEngine()
        val controller = TvRemoteController({ engine }, this, "")
        controller.open(); advanceUntilIdle()
        controller.launchOnTv(); advanceUntilIdle()
        assertEquals(listOf(ping), engine.operations)
        assertEquals("Sign in to your server to open VIPTV on the TV.", controller.launchError)
        assertFalse(controller.canLaunch)
    }

    @Test fun launchingAnAppSendsItsVizioConfig() = runTest {
        val engine = FakeEngine()
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        controller.open(); advanceUntilIdle()
        controller.launchApp(RemoteApp("Netflix", RemoteAppPayload("1", 3))); advanceUntilIdle()
        assertEquals("launchApp" to buildJsonObject { put("appId", "1"); put("nameSpace", 3) }, engine.operations.last())
        assertEquals("Netflix is opening on the TV.", controller.appNotice)
    }

    @Test fun aChipsetOverridesTheAppPayload() = runTest {
        val prime = RemoteApp("Prime", RemoteAppPayload("4", 2),
            byChipset = mapOf("MT5586" to RemoteAppPayload("3", 3)))
        val engine = FakeEngine()
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        controller.open(); advanceUntilIdle()
        controller.launchApp(prime, "MT5586"); advanceUntilIdle()
        assertEquals("launchApp" to buildJsonObject { put("appId", "3"); put("nameSpace", 3) }, engine.operations.last())
    }

    @Test fun theTransportAndPowerActionsSendTheirKeys() = runTest {
        val engine = FakeEngine()
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        controller.open(); advanceUntilIdle()
        controller.volumeUp()
        controller.volumeDown()
        controller.mute()
        controller.powerOff()
        advanceUntilIdle()
        assertEquals(listOf(ping, keyInput("VOL_UP"), keyInput("VOL_DOWN"), keyInput("MUTE_TOGGLE"), keyInput("POW_OFF")),
            engine.operations)
    }

    @Test fun inputsAreListedAndTheChosenOneIsSet() = runTest {
        val engine = FakeEngine()
        engine.outputs += complete()
        engine.outputs += VizioControllerOutput(VizioControllerOutputKind.COMPLETE, null, null, mapOf("inputs" to buildJsonArray {
            addJsonObject { put("cname", "HDMI-1"); put("name", "HDMI-1"); put("metaName", "Xbox"); put("current", false) }
            addJsonObject { put("cname", "HDMI-2"); put("name", "HDMI-2"); put("metaName", "PS5"); put("current", true) }
        }), null, false)
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        controller.open(); advanceUntilIdle()
        controller.openInputs(); advanceUntilIdle()
        assertTrue(controller.inputsOpen)
        assertEquals(listOf("Xbox", "PS5"), controller.inputList?.map { it.metaName })
        controller.selectInput("HDMI-1"); advanceUntilIdle()
        assertFalse(controller.inputsOpen)
        assertEquals("setInput" to buildJsonObject { put("input", "HDMI-1") }, engine.operations.last())
    }

    @Test fun retryRechecksReachabilityAfterAFailure() = runTest {
        val engine = FakeEngine().apply { outputs += error(VizioFailureKind.TRANSPORT); outputs += complete() }
        val controller = TvRemoteController({ engine }, this, receiverUrl)
        controller.open(); advanceUntilIdle()
        assertFalse(controller.online)
        controller.retry(); advanceUntilIdle()
        assertTrue(controller.online)
        assertEquals(listOf(ping, ping), engine.operations)
    }

    @Test fun aTvThatDoesNotAnswerIsLookedForOnceAndThenChecked() = runTest {
        val engine = FakeEngine().apply { outputs += error(VizioFailureKind.TRANSPORT) }
        val found = CompletableDeferred<Boolean>()
        var searches = 0
        val controller = TvRemoteController({ engine }, this, receiverUrl, relocate = { searches++; found.await() })
        controller.open(); runCurrent()
        assertTrue(controller.looking)
        assertFalse(controller.online)
        controller.retry(); runCurrent()
        assertEquals(1, searches, "Looking is not restarted while it runs")
        assertEquals(listOf(ping), engine.operations)

        found.complete(true); advanceUntilIdle()
        assertFalse(controller.looking)
        assertTrue(controller.online)
        assertEquals(1, searches)
    }

    @Test fun aSearchThatFindsNothingEndsAndTryAgainSearchesAgain() = runTest {
        val engine = FakeEngine()
        var searches = 0
        val controller = TvRemoteController({ engine }, this, receiverUrl, relocate = { if (searches++ == 0) false else throw IllegalStateException("no Wi-Fi") })
        repeat(2) { round ->
            engine.outputs += error(VizioFailureKind.TRANSPORT)
            if (round == 0) controller.open() else controller.retry()
            advanceUntilIdle()
            assertFalse(controller.looking)
            assertFalse(controller.online)
            assertEquals(round + 1, searches)
        }
    }

    @Test fun aFoundTvThatStopsAnsweringIsNotLookedForInALoop() = runTest {
        val engine = FakeEngine().apply { repeat(2) { outputs += error(VizioFailureKind.TRANSPORT) } }
        var searches = 0
        val controller = TvRemoteController({ engine }, this, receiverUrl, relocate = { searches++; true })
        controller.open(); advanceUntilIdle()
        assertEquals(1, searches)
        assertFalse(controller.online)
        assertFalse(controller.looking)
    }

    @Test fun aTvThatAnswersWithARefusalIsNotLookedFor() = runTest {
        for (kind in listOf(VizioFailureKind.AUTHENTICATION, VizioFailureKind.HTTPSTATUS)) {
            val engine = FakeEngine().apply { outputs += error(kind) }
            var searches = 0
            val controller = TvRemoteController({ engine }, this, receiverUrl, relocate = { searches++; true })
            controller.open(); advanceUntilIdle()
            assertEquals(0, searches, "$kind came from the TV's own address")
            assertFalse(controller.online)
        }
    }

    @Test fun closingTheRemoteStopsLooking() = runTest {
        val engine = FakeEngine().apply { outputs += error(VizioFailureKind.TRANSPORT) }
        var cancelled = false
        val controller = TvRemoteController({ engine }, this, receiverUrl, relocate = {
            try { CompletableDeferred<Boolean>().await() } finally { cancelled = true }
        })
        controller.open(); runCurrent()
        assertTrue(controller.looking)
        controller.close(); advanceUntilIdle()
        assertTrue(cancelled)
        assertFalse(controller.looking)
    }

    @Test fun swipeMapsDistantGesturesToDirectionsAndIgnoresShortOnes() {
        assertEquals(VizioRemoteKey.UP, remoteSwipeKey(0f, -50f, 32f))
        assertEquals(VizioRemoteKey.DOWN, remoteSwipeKey(0f, 50f, 32f))
        assertEquals(VizioRemoteKey.LEFT, remoteSwipeKey(-50f, 0f, 32f))
        assertEquals(VizioRemoteKey.RIGHT, remoteSwipeKey(50f, 0f, 32f))
        assertEquals(VizioRemoteKey.RIGHT, remoteSwipeKey(40f, 30f, 32f))
        assertNull(remoteSwipeKey(10f, 10f, 32f))
    }
}

private fun complete() = VizioControllerOutput(VizioControllerOutputKind.COMPLETE, null, null, null, null, false)

private fun error(kind: VizioFailureKind) = VizioControllerOutput(
    VizioControllerOutputKind.ERROR, null, null, null,
    VizioFailure(kind, "failed", false, null), false,
)