package org.viptv.app

import org.viptv.app.player.TimingOffsets
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import java.util.UUID
import java.util.prefs.Preferences
import kotlin.test.*

class SourceMemoryTrimTest {
    private class StrictStore(val limit: Int = 8192, var raw: String? = null) : SourceMemoryStore {
        override fun read(): String? = raw
        override fun write(value: String) {
            if (value.length > limit) throw IllegalArgumentException("Value too long: ${value.length}")
            raw = value
        }
    }

    private fun show(n: Int) = Card(MediaIdentity("tt%07d".format(n), "series", emptyList()), provider_id = "catalog", title = "Show $n", badges = emptyList())
    private fun source(n: Int) = SourceCandidate("row-$n", "addon:example", "Show $n 1080p", audio_languages = listOf("en"),
        presentation = SourcePresentation(provider_name = "Example", source_id = "release-$n"))
    private fun offsetSource(n: Int) = SourceCandidate("off-$n", "addon:example", "Show $n", binge_group = "group-$n")

    @Test fun everyRememberedSourceReachesAStoreThatRefusesLongValues() {
        val store = StrictStore()
        val book = SourceMemoryBook(store)
        val lost = (1..200).firstOrNull { n ->
            book.remember("default", show(n), source(n))
            SourceMemoryBook(store).entry("default", show(n)) == null
        }
        val saved = store.raw?.length
        assertNull(lost, "show number $lost was not saved; the stored record stays at $saved characters")
    }

    @Test fun newestSourceOffsetAndChannelSurviveARestartAndOldestGoFirst() {
        val store = StrictStore()
        val book = SourceMemoryBook(store)
        for (n in 1..200) {
            book.remember("default", show(n), source(n))
            book.rememberChannel("default", "channel-$n")
            book.rememberOffsets("default", offsetSource(n), TimingOffsets(1000L * n, 2000L * n))
        }
        assertTrue(store.raw!!.length <= 8192)
        val restarted = SourceMemoryBook(StrictStore(8192, store.raw))
        assertNotNull(restarted.entry("default", show(200)))
        assertEquals(TimingOffsets(200_000, 400_000), restarted.offsets("default", offsetSource(200)))
        assertEquals("channel-200", restarted.recentChannels("default").first())
        assertNull(restarted.entry("default", show(1)), "the oldest entry is dropped first")
    }

    @Test fun anExistingRecordAtTheLimitStillSaves() {
        val full = SourceMemoryRecord(entries = (1..59).associate { n ->
            sourceMemoryKey("default", show(n)) to RememberedSource("addon:example", listOf("en"), "Example", "release-$n")
        })
        val encoded = encodeSourceMemory(full)
        assertTrue(encoded.length <= 8192, "fixture must fit: ${encoded.length}")
        val store = StrictStore(8192, encoded)
        SourceMemoryBook(store).remember("default", show(60), source(60))
        val restarted = SourceMemoryBook(StrictStore(8192, store.raw))
        assertNotNull(restarted.entry("default", show(60)))
        assertTrue(store.raw!!.length <= 8192)
    }

    @Test fun theDesktopStoreAcceptsAndReadsBackTheTrimmedRecord() {
        val node = Preferences.userRoot().node("org/viptv/app/test/source-memory-${UUID.randomUUID()}")
        try {
            val store = DesktopSourceMemoryStore(node, "memory-v1")
            val book = SourceMemoryBook(store)
            for (n in 1..200) book.remember("default", show(n), source(n))
            val saved = store.read()
            assertNotNull(saved)
            assertTrue(saved.length <= Preferences.MAX_VALUE_LENGTH)
            assertEquals(Preferences.MAX_VALUE_LENGTH, sourceMemoryMaxLength())
            val restarted = SourceMemoryBook(DesktopSourceMemoryStore(node, "memory-v1"))
            assertNotNull(restarted.entry("default", show(200)))
            assertNull(restarted.entry("default", show(1)))
        } finally { runCatching { node.removeNode() } }
    }
}
