package org.viptv.app.watchnext

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import androidx.tvprovider.media.tv.TvContractCompat.PreviewProgramColumns.COLUMN_BROWSABLE
import androidx.tvprovider.media.tv.TvContractCompat.PreviewProgramColumns.COLUMN_INTENT_URI
import androidx.tvprovider.media.tv.TvContractCompat.PreviewProgramColumns.COLUMN_INTERNAL_PROVIDER_ID
import androidx.tvprovider.media.tv.TvContractCompat.PreviewPrograms.COLUMN_EPISODE_DISPLAY_NUMBER
import androidx.tvprovider.media.tv.TvContractCompat.PreviewPrograms.COLUMN_TITLE
import androidx.tvprovider.media.tv.TvContractCompat.WatchNextPrograms
import androidx.tvprovider.media.tv.TvContractCompat.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS
import java.util.concurrent.CopyOnWriteArrayList

/** The TV provider as an ordinary app sees it: its own rows only, no selection, and `browsable` is the system's. */
class FakeTvProvider : ContentProvider() {
    private val rows = linkedMapOf<Long, ContentValues>()
    private var nextId = 1L
    val writes = CopyOnWriteArrayList<String>()

    override fun onCreate() = true
    override fun getType(uri: Uri): String = WatchNextPrograms.CONTENT_TYPE

    @Synchronized override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor {
        if (selection != null) throw SecurityException("Selection not allowed for $uri")
        val columns = requireNotNull(projection)
        return MatrixCursor(columns).apply {
            rows.forEach { (id, values) -> addRow(columns.map { if (it == WatchNextPrograms._ID) id else values.get(it) }) }
        }
    }

    @Synchronized override fun insert(uri: Uri, values: ContentValues?): Uri {
        require(uri == WatchNextPrograms.CONTENT_URI) { "Unknown URL $uri" }
        val row = checked(values)
        row.put(COLUMN_BROWSABLE, 1)
        val id = nextId++
        rows[id] = row
        writes += "insert ${row.getAsString(COLUMN_TITLE)}"
        return ContentUris.withAppendedId(uri, id)
    }

    @Synchronized override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int {
        if (selection != null) throw SecurityException("Selection not allowed for $uri")
        val row = rows[ContentUris.parseId(uri)] ?: return 0
        row.putAll(checked(values))
        writes += "update ${row.getAsString(COLUMN_TITLE)}"
        return 1
    }

    @Synchronized override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int {
        if (selection != null) throw SecurityException("Selection not allowed for $uri")
        if (uri == WatchNextPrograms.CONTENT_URI) return rows.size.also { if (it > 0) writes += "clear"; rows.clear() }
        val row = rows.remove(ContentUris.parseId(uri)) ?: return 0
        writes += "delete ${row.getAsString(COLUMN_TITLE)}"
        return 1
    }

    private fun checked(values: ContentValues?): ContentValues {
        val given = ContentValues(requireNotNull(values))
        require(!given.containsKey(COLUMN_BROWSABLE)) { "browsable is the system's" }
        return given
    }

    @Synchronized fun shelf(): List<ContentValues> = rows.values.filter { it.getAsInteger(COLUMN_BROWSABLE) == 1 }
        .sortedByDescending { it.getAsLong(COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS) }.map(::ContentValues)

    fun titles(): List<String> = shelf().map { row ->
        listOfNotNull(row.getAsString(COLUMN_TITLE), row.getAsString(COLUMN_EPISODE_DISPLAY_NUMBER)?.let { "E$it" }).joinToString(" ")
    }

    fun row(title: String): ContentValues = shelf().single { it.getAsString(COLUMN_TITLE) == title }

    @Synchronized fun all(): List<ContentValues> = rows.values.map(::ContentValues)

    @Synchronized fun userRemoves(title: String) {
        rows.values.single { it.getAsString(COLUMN_TITLE) == title }.put(COLUMN_BROWSABLE, 0)
    }
}

internal fun ContentValues.openUri(): String = getAsString(COLUMN_INTENT_URI)
internal fun ContentValues.contentKey(): String = getAsString(COLUMN_INTERNAL_PROVIDER_ID)
