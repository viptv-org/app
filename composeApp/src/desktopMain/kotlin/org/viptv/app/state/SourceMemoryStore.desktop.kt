package org.viptv.app.state

import java.util.prefs.Preferences

internal class DesktopSourceMemoryStore(private val node: Preferences, private val key: String) : SourceMemoryStore {
    override fun read(): String? = node.get(key, null)

    override fun write(value: String) {
        node.put(key, value)
        node.flush()
    }
}

internal actual fun platformSourceMemoryStore(record: MemoryRecord): SourceMemoryStore = DesktopSourceMemoryStore(
    Preferences.userRoot().node("org/viptv/app/source-memory"),
    when (record) {
        MemoryRecord.Sources -> "memory-v1"
        MemoryRecord.Series -> "series-v1"
    })

internal actual fun sourceMemoryMaxLength(): Int = Preferences.MAX_VALUE_LENGTH
