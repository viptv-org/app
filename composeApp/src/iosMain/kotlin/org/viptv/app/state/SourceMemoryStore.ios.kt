package org.viptv.app.state

import platform.Foundation.NSUserDefaults

private class IosSourceMemoryStore(private val key: String) : SourceMemoryStore {
    override fun read(): String? = NSUserDefaults.standardUserDefaults.stringForKey(key)

    override fun write(value: String) { NSUserDefaults.standardUserDefaults.setObject(value, key) }
}

internal actual fun platformSourceMemoryStore(record: MemoryRecord): SourceMemoryStore = IosSourceMemoryStore(when (record) {
    MemoryRecord.Sources -> "viptv.source.memory.v1"
    MemoryRecord.Series -> "viptv.series.memory.v1"
})

internal actual fun sourceMemoryMaxLength(): Int = 16_000
