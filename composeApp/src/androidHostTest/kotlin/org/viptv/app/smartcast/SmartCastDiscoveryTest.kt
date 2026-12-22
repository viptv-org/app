package org.viptv.app.smartcast

import org.viptv.app.RecordedList

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.viptv.app.features.settings.VizioTv
import org.viptv.engine.wire.VizioDiscoveryCandidate
import org.viptv.engine.wire.VizioFailure
import org.viptv.engine.wire.VizioFailureKind
import org.viptv.engine.wire.VizioPlatformSupport
import org.viptv.engine.wire.VizioTransportSupport

class SmartCastDiscoveryTest {
    private class FakeNative(candidates: List<VizioDiscoveryCandidate>) : SmartCastNative {
        private val results = candidates
        override fun discoveryCandidates(subnet: String) = VizioCandidatesResult.Ok(results)
        override fun deviceinfoName(body: String) = "Vizio TV"
        override fun platformSupport(platform: String) = VizioPlatformSupport(true, VizioTransportSupport.NATIVE, "ok")
        override fun planRequest(operation: String, input: String) =
            VizioRequestResult.Err(VizioFailure(VizioFailureKind.INVALIDINPUT, "no", false, null))
        override fun parseResponse(status: Int, body: String, allowStatusless: Boolean) =
            VizioResponseResult.Err(VizioFailure(VizioFailureKind.INVALIDINPUT, "no", false, null))
    }

    private fun candidate(host: String, port: Int) = VizioDiscoveryCandidate("$host:$port", port)

    @Test fun deduplicatesAHostAcrossItsTwoPorts() = runTest {
        val probed = RecordedList<String>()
        val probe: suspend (String) -> VizioTv? = { origin -> probed += origin; VizioTv("TV", origin) }
        val discovery = SmartCastDiscovery(
            FakeNative(listOf(candidate("200.0.0.1", 7345), candidate("200.0.0.1", 9000), candidate("200.0.0.2", 7345))),
            probe,
        )
        val results = discovery.search("200.0.0")
        assertEquals(setOf("https://200.0.0.1:7345", "https://200.0.0.2:7345"), results.map { it.origin }.toSet())
        assertEquals(3, probed.size)
    }

    @Test fun anUnreachableHostNeverAbortsTheScan() = runTest {
        val probe: suspend (String) -> VizioTv? = { origin -> if (origin.contains("200.0.0.1")) null else VizioTv("TV", origin) }
        val discovery = SmartCastDiscovery(
            FakeNative(listOf(candidate("200.0.0.1", 7345), candidate("200.0.0.2", 7345))),
            probe,
        )
        val results = discovery.search("200.0.0")
        assertEquals(listOf("https://200.0.0.2:7345"), results.map { it.origin })
    }

    @Test fun publishesProgressivelyAndRespectsTheResultLimit() = runTest {
        val collected = mutableListOf<String>()
        val candidates = (1..5).map { candidate("200.0.0.$it", 7345) }
        val discovery = SmartCastDiscovery(
            FakeNative(candidates),
            { origin -> VizioTv("TV", origin) },
        )
        val results = discovery.search("200.0.0", resultLimit = 2) { collected += it.origin }
        assertEquals(2, results.size)
        assertEquals(results.map { it.origin }, collected)
    }

    @Test fun probeAcceptsBareAddressesAndCanonicalizesTheOrigin() = runTest {
        val probed = RecordedList<String>()
        val discovery = SmartCastDiscovery(FakeNative(emptyList()), { origin -> probed += origin; null })
        discovery.probe("200.0.0.9")
        assertEquals(listOf("https://200.0.0.9:7345"), probed)
    }

    @Test fun theScanAsksTheCurrentPortBeforeTheLegacyOne() = runTest {
        val probed = RecordedList<String>()
        val discovery = SmartCastDiscovery(
            FakeNative(listOf(candidate("200.0.2.1", 9000), candidate("200.0.2.1", 7345))),
            { origin -> probed += origin; null },
        )
        discovery.search("200.0.2")
        assertEquals(listOf("https://200.0.2.1:7345", "https://200.0.2.1:9000"), probed)
    }

    @Test fun anSsdpResponderIsProbedBeforeTheSubnetScanFinishes() = runTest {
        val found = mutableListOf<String>()
        val discovery = SmartCastDiscovery(
            FakeNative((1..254).map { candidate("200.0.1.$it", 7345) }),
            { origin ->
                if (origin.contains("200.0.0.7")) VizioTv("Responder", SmartCastTransport.canonicalOrigin(origin)) else { delay(100); null }
            },
            responders = { listOf("200.0.0.7") },
        )
        val results = discovery.search("200.0.0") { found += it.origin }
        assertEquals(listOf("https://200.0.0.7:7345"), found)
        assertEquals(listOf("https://200.0.0.7:7345"), results.map { it.origin })
    }

    @Test fun deviceinfoSeparatesTelevisionsFromSpeakersAndKeepsTheModel() {
        val speaker = smartCastDeviceInfo("""{"ITEMS":[{"VALUE":{"SETTINGS_ROOT":"audio_settings","MODEL_NAME":"SP30-E0"}}]}""")
        assertTrue(speaker.audio)
        assertEquals("SP30-E0", speaker.model)
        val tv = smartCastDeviceInfo("""{"ITEMS":[{"VALUE":{"SETTINGS_ROOT":"tv_settings","MODEL_NAME":"V4K75X-0804"}}]}""")
        assertFalse(tv.audio)
        assertEquals("V4K75X-0804", tv.model)
        val bare = smartCastDeviceInfo("""{"ITEM":{"VALUE":{"SETTINGS_ROOT":"tv_settings"}}}""")
        assertFalse(bare.audio)
        assertNull(bare.model)
        assertFalse(smartCastDeviceInfo("""{"ITEMS":[{"VALUE":{"CAST_NAME":"Living Room"}}]}""").audio)
        assertFalse(smartCastDeviceInfo("not json").audio)
        val withChipset = smartCastDeviceInfo("""{"ITEMS":[{"VALUE":{"SETTINGS_ROOT":"tv_settings","MODEL_NAME":"V4K75X-0804","BINARIES":{"ViziOS":"mtk5586f-1.8.1738.1"}}}]}""")
        assertEquals("MT5586", withChipset.chipset)
    }

    @Test fun aResponderThatDoesNotAnswerAsAVizioIsDropped() = runTest {
        val discovery = SmartCastDiscovery(
            FakeNative(emptyList()),
            { origin -> if (origin.contains(":9000")) VizioTv("Legacy", origin) else null },
            responders = { listOf("200.0.0.8") },
        )
        val results = discovery.search("200.0.0")
        assertEquals(listOf("https://200.0.0.8:9000"), results.map { it.origin })
    }
}
