package org.viptv.app

import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadSink

internal class MemoryDownloadFiles : DownloadFiles {
    val stored = mutableMapOf<String, ByteArray>()
    private var book: String? = null
    override fun size(name: String) = stored[name]?.size?.toLong() ?: 0L
    override fun open(name: String, append: Boolean) = object : DownloadSink {
        init { if (!append) stored[name] = ByteArray(0) }
        override fun write(bytes: ByteArray, count: Int) { stored[name] = stored.getValue(name) + bytes.copyOf(count) }
        override fun close() = Unit
    }
    override fun write(name: String, bytes: ByteArray) { stored[name] = bytes }
    override fun read(name: String): ByteArray? = stored[name]
    override fun delete(name: String) { stored.remove(name) }
    override fun path(name: String) = "/memory/$name"
    override fun freeBytes() = 100L * FakeDownloads.GIB
    override fun readBook() = book
    override fun writeBook(text: String) { book = text }
}
