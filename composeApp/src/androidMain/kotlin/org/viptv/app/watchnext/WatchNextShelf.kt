package org.viptv.app.watchnext

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.edit
import androidx.tvprovider.media.tv.TvContractCompat.PreviewProgramColumns
import androidx.tvprovider.media.tv.TvContractCompat.WatchNextPrograms
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.viptv.app.state.HomeScreenOwner
import org.viptv.engine.wire.Card
import java.security.MessageDigest
import java.util.UUID

@Serializable
internal data class ShownTitle(val id: String, val key: String, val watchedAtMillis: Long, val card: Card)

@Serializable
internal data class WatchNextMemory(val owner: HomeScreenOwner? = null, val shown: List<ShownTitle> = emptyList(),
    val dismissed: Map<String, Long> = emptyMap())

internal class WatchNextShelf(private val context: Context, private val open: (String) -> Intent) {
    private class Row(val id: Long, val browsable: Boolean, val values: ContentValues) {
        val contentId: String? get() = values.getAsString(PreviewProgramColumns.COLUMN_INTERNAL_PROVIDER_ID)
    }

    private val resolver get() = context.contentResolver
    private val preferences get() = context.getSharedPreferences("watch_next", Context.MODE_PRIVATE)
    private val codec = Json { ignoreUnknownKeys = true }

    fun find(id: String): Pair<HomeScreenOwner, Card>? = synchronized(gate) {
        val memory = memory()
        val owner = memory.owner ?: return null
        memory.shown.find { it.id == id }?.let { owner to it.card }
    }

    fun claim(owner: HomeScreenOwner) {
        if (synchronized(gate) { memory().owner } != owner) clear()
    }

    fun clear() = change {
        val memory = withDismissals(memory(), rows())
        resolver.delete(WatchNextPrograms.CONTENT_URI, null, null)
        save(memory.copy(owner = null, shown = emptyList()))
    }

    fun collectDismissed() = change {
        val rows = rows()
        save(withDismissals(memory(), rows))
        rows.filterNot { it.browsable }.forEach(::delete)
    }

    fun show(owner: HomeScreenOwner, titles: List<WatchNextTitle>) = change {
        val rows = rows()
        val known = withDismissals(memory(), rows).let { if (it.owner == owner) it else it.copy(owner = owner, shown = emptyList()) }
        val wanted = titles.filter { title -> known.dismissed[dismissalKey(owner, title.key)]?.let { title.watchedAtMillis > it } ?: true }
        val shown = wanted.map { title ->
            ShownTitle(known.shown.find { it.key == title.key }?.id ?: UUID.randomUUID().toString(), title.key, title.watchedAtMillis, title.card)
        }
        // Written first: a row is only ever published for a title a press can still find.
        save(known.copy(shown = shown, dismissed = known.dismissed - wanted.map { dismissalKey(owner, it.key) }.toSet()))
        val live = rows.filter { it.browsable }.associateBy { it.contentId }
        val ids = shown.mapTo(mutableSetOf()) { it.id }
        rows.filterNot { it.contentId in ids && live[it.contentId] === it }.forEach(::delete)
        val engaged = engagementTimes(wanted)
        wanted.forEachIndexed { at, title ->
            val values = title.contentValues(shown[at].id, engaged[at], open(shown[at].id))
            val row = live[shown[at].id]
            if (row == null) resolver.insert(WatchNextPrograms.CONTENT_URI, values)
            else if (row.values.published() != values.published()) resolver.update(row.uri(), values, null, null)
        }
    }

    private fun Row.uri() = ContentUris.withAppendedId(WatchNextPrograms.CONTENT_URI, id)

    private fun delete(row: Row) { resolver.delete(row.uri(), null, null) }

    private fun rows(): List<Row> = resolver.query(WatchNextPrograms.CONTENT_URI, rowProjection, null, null, null)?.use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val values = ContentValues()
                rowProjection.forEachIndexed { at, column -> values.put(column, cursor.getString(at)) }
                add(Row(values.getAsLong(WatchNextPrograms._ID), values.getAsString(PreviewProgramColumns.COLUMN_BROWSABLE) != "0", values))
            }
        }
    }.orEmpty()

    // An app can't make a dismissed row browsable again, so the dismissal is remembered here and the row is dropped.
    private fun withDismissals(memory: WatchNextMemory, rows: List<Row>): WatchNextMemory {
        val owner = memory.owner ?: return memory
        val hidden = rows.filterNot { it.browsable }.mapNotNull { it.contentId }.toSet()
        if (hidden.isEmpty()) return memory
        val (gone, left) = memory.shown.partition { it.id in hidden }
        val dismissed = memory.dismissed + gone.associate { dismissalKey(owner, it.key) to it.watchedAtMillis }
        return memory.copy(shown = left, dismissed = dismissed.entries.toList().takeLast(DISMISSED_CAP).associate { it.key to it.value })
    }

    private fun dismissalKey(owner: HomeScreenOwner, title: String): String =
        MessageDigest.getInstance("SHA-256").digest(codec.encodeToString(listOf(owner.server, owner.account, owner.profile, title)).encodeToByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun memory(): WatchNextMemory = preferences.getString(MEMORY, null)
        ?.let { runCatching { codec.decodeFromString<WatchNextMemory>(it) }.getOrNull() } ?: WatchNextMemory()

    private fun save(memory: WatchNextMemory) {
        if (memory != memory()) preferences.edit(commit = true) { putString(MEMORY, codec.encodeToString(memory)) }
    }

    private fun change(write: () -> Unit) = synchronized(gate) {
        try { write() }
        catch (error: RuntimeException) { Log.w("VIPTV_WATCH_NEXT", "The home screen row was not updated: ${error.javaClass.simpleName}") }
        Unit
    }

    private companion object {
        val gate = Any()
        const val MEMORY = "memory"
        const val DISMISSED_CAP = 200
    }
}
