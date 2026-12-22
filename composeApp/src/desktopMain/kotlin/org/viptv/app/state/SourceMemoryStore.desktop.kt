package org.viptv.app.state

import java.util.prefs.Preferences

private class DesktopSourceMemoryStore(private val key: String) : SourceMemoryStore {
    private val node = Preferences.userRoot().node("org/viptv/app/source-memory")

    override fun read(): String? = node.get(key, null)

    override fun write(value: String) {
        node.put(key, value)
        node.flush()
    }
}

internal actual fun platformSourceMemoryStore(record: MemoryRecord): SourceMemoryStore = DesktopSourceMemoryStore(when (record) {
    MemoryRecord.Sources -> "memory-v1"
    MemoryRecord.Series -> "series-v1"
})
