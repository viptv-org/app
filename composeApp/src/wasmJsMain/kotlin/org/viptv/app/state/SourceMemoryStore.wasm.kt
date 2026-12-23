package org.viptv.app.state

import kotlinx.browser.window

// localStorage throws when a browser blocks site data; a miss is not fatal.
private class BrowserSourceMemoryStore(private val key: String) : SourceMemoryStore {
    override fun read(): String? = runCatching { window.localStorage.getItem(key) }.getOrNull()

    override fun write(value: String) { runCatching { window.localStorage.setItem(key, value) } }
}

internal actual fun platformSourceMemoryStore(record: MemoryRecord): SourceMemoryStore = BrowserSourceMemoryStore(when (record) {
    MemoryRecord.Sources -> "viptv.source.memory.v1"
    MemoryRecord.Series -> "viptv.series.memory.v1"
})

internal actual fun sourceMemoryMaxLength(): Int = 16_000
