package org.viptv.app

import org.viptv.app.state.LiveRecentLimit
import org.viptv.app.state.SourceMemoryBook
import org.viptv.app.state.SourceMemoryStore
import kotlin.test.*

class LiveRecentChannelsTest {
    private class Store(var raw: String? = null) : SourceMemoryStore {
        override fun read(): String? = raw
        override fun write(value: String) { raw = value }
    }

    @Test fun recentChannelsSurviveARestartPerProfile() {
        val store = Store()
        SourceMemoryBook(store).apply {
            rememberChannel("1", "cbs"); rememberChannel("1", "nesn"); rememberChannel("1", "cbs")
            rememberChannel("2", "msg")
        }
        val restarted = SourceMemoryBook(store)
        assertEquals(listOf("cbs", "nesn"), restarted.recentChannels("1"), "the latest first, each channel once")
        assertEquals(listOf("msg"), restarted.recentChannels("2"), "each profile keeps its own list")
        assertEquals(emptyList(), restarted.recentChannels("3"))
    }

    @Test fun onlyTheLastTwentyChannelsAreKept() {
        val book = SourceMemoryBook(Store())
        repeat(LiveRecentLimit + 5) { book.rememberChannel("1", "ch-$it") }
        val recent = book.recentChannels("1")
        assertEquals(LiveRecentLimit, recent.size)
        assertEquals("ch-${LiveRecentLimit + 4}", recent.first())
        assertEquals("ch-5", recent.last())
    }
}
