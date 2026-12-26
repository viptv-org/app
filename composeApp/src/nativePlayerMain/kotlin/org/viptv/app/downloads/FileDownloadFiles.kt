package org.viptv.app.downloads

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

internal class FileDownloadFiles(private val directory: File, private val bookFile: File = File(directory, "downloads.json")) : DownloadFiles {
    init { directory.mkdirs() }

    override fun size(name: String): Long = File(directory, name).takeIf { it.isFile }?.length() ?: 0L

    override fun open(name: String, append: Boolean): DownloadSink {
        val stream = FileOutputStream(File(directory, name), append)
        return object : DownloadSink {
            override fun write(bytes: ByteArray, count: Int) = stream.write(bytes, 0, count)
            override fun close() = stream.close()
        }
    }

    override fun write(name: String, bytes: ByteArray) {
        val target = File(directory, name)
        val staged = File(directory, name + ".tmp")
        try {
            staged.writeBytes(bytes)
            if (!staged.renameTo(target)) {
                target.delete()
                if (!staged.renameTo(target)) throw IOException("Could not store $name")
            }
        } catch (error: Exception) {
            staged.delete()
            throw error
        }
    }

    override fun read(name: String): ByteArray? = File(directory, name).takeIf { it.isFile }?.readBytes()

    override fun readRange(name: String, offset: Long, count: Int): ByteArray {
        val file = File(directory, name).takeIf { it.isFile } ?: return ByteArray(0)
        if (offset < 0 || count <= 0 || offset >= file.length()) return ByteArray(0)
        val length = minOf(count.toLong(), file.length() - offset).toInt()
        RandomAccessFile(file, "r").use { access ->
            access.seek(offset)
            val bytes = ByteArray(length)
            var read = 0
            while (read < length) {
                val step = access.read(bytes, read, length - read)
                if (step <= 0) break
                read += step
            }
            return if (read == length) bytes else bytes.copyOf(read)
        }
    }

    override fun delete(name: String) { File(directory, name).delete() }

    override fun path(name: String): String = File(directory, name).absolutePath

    override fun freeBytes(): Long = directory.usableSpace

    override fun readBook(): String? = bookFile.takeIf { it.isFile }?.readText()

    override fun writeBook(text: String) {
        val staged = File(bookFile.parentFile, bookFile.name + ".tmp")
        staged.writeText(text)
        if (!staged.renameTo(bookFile)) { bookFile.delete(); staged.renameTo(bookFile) }
    }
}
