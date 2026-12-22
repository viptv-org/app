package org.viptv.app.state

import android.content.Context

object AndroidSourceMemory {
    @Volatile private var context: Context? = null

    fun attach(context: Context) { this.context = context.applicationContext }

    internal fun store(key: String): SourceMemoryStore? = context?.let { AndroidSourceMemoryStore(it, key) }
}

private class AndroidSourceMemoryStore(private val context: Context, private val key: String) : SourceMemoryStore {
    private val preferences get() = context.getSharedPreferences("source-memory", Context.MODE_PRIVATE)

    override fun read(): String? = preferences.getString(key, null)

    override fun write(value: String) { preferences.edit().putString(key, value).apply() }
}

internal actual fun platformSourceMemoryStore(record: MemoryRecord): SourceMemoryStore = AndroidSourceMemory.store(when (record) {
    MemoryRecord.Sources -> "memory-v1"
    MemoryRecord.Series -> "series-v1"
}) ?: EmptySourceMemoryStore

internal actual fun sourceMemoryMaxLength(): Int = 16_000
