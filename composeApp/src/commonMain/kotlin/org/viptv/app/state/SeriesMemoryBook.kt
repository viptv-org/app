package org.viptv.app.state

import org.viptv.app.connection.SeriesMemory
import org.viptv.engine.wire.Card

internal class SeriesMemoryBook(private val store: SourceMemoryStore = EmptySourceMemoryStore) : ProfileMemory {
    private var series: Map<String, SeriesMemory> = runCatching { store.read() }.getOrNull()
        ?.let { runCatching { memoryJson.decodeFromString<Map<String, SeriesMemory>>(it) }.getOrNull() }.orEmpty()

    fun entry(profile: String, card: Card): SeriesMemory? = series[sourceMemoryKey(profile, card)]

    fun remember(profile: String, card: Card, memory: SeriesMemory) {
        val key = sourceMemoryKey(profile, card)
        if (series[key] == memory && series.keys.last() == key) return
        replace(series - key + (key to memory))
    }

    fun forget(profile: String, card: Card) = keep { it != sourceMemoryKey(profile, card) }

    override fun forgetProfile(profile: String) = keep { !it.startsWith(profileMemoryPrefix(profile)) }

    override fun clear() = keep { false }

    private fun keep(wanted: (String) -> Boolean) {
        val kept = series.filterKeys(wanted)
        if (kept.size < series.size) replace(kept)
    }

    private fun replace(next: Map<String, SeriesMemory>) {
        val (trimmed, encoded) = trimToLength(next.keepNewest(MAX_SERIES), MAX_LENGTH, { memoryJson.encodeToString(it) }, { it.withoutOldest() })
        series = trimmed
        runCatching { store.write(encoded) }
    }

    companion object {
        const val MAX_SERIES = 100
        // java.util.prefs refuses values over 8,192 characters.
        const val MAX_LENGTH = 8_000
    }
}
