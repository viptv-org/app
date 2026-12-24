package org.viptv.app.updates

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.viptv.app.connection.VIPTV_CLIENT_HEADER
import org.viptv.app.connection.ViptvClientIdentity

class UpdateDownloads(val directory: File, private val extension: (UpdateFeed) -> String) {

    fun file(feed: UpdateFeed) = File(directory, "viptv-${feed.versionCode}-${feed.sha256.take(12)}${extension(feed)}")
    private fun partialFile(feed: UpdateFeed) = File(directory, file(feed).name + ".part")

    private val record = File(directory, "download.json")
    var saved: SavedDownload?
        get() = try { Json.decodeFromString(SavedDownload.serializer(), record.readText()) }
            catch (_: IOException) { null }
            catch (_: IllegalArgumentException) { null }
        set(value) {
            if (value == null) { record.delete(); return }
            try { directory.mkdirs(); record.writeText(Json.encodeToString(SavedDownload.serializer(), value)) }
            catch (_: IOException) { record.delete() }
        }

    suspend fun fetchFeed(url: String): String = withContext(Dispatchers.IO) {
        val connection = openFollowingRedirects(url) { it.setRequestProperty("Cache-Control", "no-cache") }
        try {
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) throw UpdateFeedException("No update feed at $url", missing = true)
            if (code != HttpURLConnection.HTTP_OK) throw IOException("Update feed returned HTTP $code")
            connection.inputStream.use { input ->
                val bytes = input.readAtMost(MAX_FEED_BYTES + 1)
                if (bytes.size > MAX_FEED_BYTES) throw IOException("Update feed is too large")
                bytes.decodeToString()
            }
        } finally { connection.disconnect() }
    }

    suspend fun download(feed: UpdateFeed, progress: (bytes: Long) -> Unit) = withContext(Dispatchers.IO) {
        directory.mkdirs()
        val target = file(feed)
        val partial = partialFile(feed)
        if (partial.length() > feed.size) partial.delete()
        val offset = partial.length()
        val connection = openFollowingRedirects(feed.url) { if (offset > 0) it.setRequestProperty("Range", "bytes=$offset-") }
        try {
            val code = connection.responseCode
            val append = when (code) {
                HttpURLConnection.HTTP_PARTIAL -> offset > 0
                HttpURLConnection.HTTP_OK -> false
                // The partial file is already complete, or the server lost track of it: start over next time.
                416 -> { partial.delete(); throw IOException("Range not satisfiable") }
                else -> throw IOException("Update download returned HTTP $code")
            }
            var written = if (append) offset else 0L
            progress(written)
            connection.inputStream.use { input ->
                FileOutputStream(partial, append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        written += count
                        if (written > feed.size) { partial.delete(); throw UpdateVerificationException("Larger than the feed's size") }
                        output.write(buffer, 0, count)
                        progress(written)
                    }
                }
            }
            // Short: the connection dropped. Keep the partial file so the retry resumes it.
            if (written < feed.size) throw IOException("Update download ended at $written of ${feed.size} bytes")
        } finally { connection.disconnect() }
        if (!downloadMatches(feed, partial.length(), sha256(partial))) {
            partial.delete()
            throw UpdateVerificationException("Size or SHA-256 does not match the feed")
        }
        target.delete()
        if (!partial.renameTo(target)) throw IOException("Could not store the update")
    }

    suspend fun hasVerifiedDownload(feed: UpdateFeed): Boolean = withContext(Dispatchers.IO) {
        val file = file(feed)
        file.isFile && downloadMatches(feed, file.length(), sha256(file))
    }

    suspend fun requireVerified(feed: UpdateFeed): File {
        val file = file(feed)
        if (!hasVerifiedDownload(feed)) { file.delete(); throw UpdateVerificationException("The downloaded update changed on disk") }
        return file
    }

    fun deleteDownloads(keep: UpdateFeed?) {
        val kept = keep?.let { setOf(file(it).name, partialFile(it).name, record.name) }.orEmpty()
        directory.listFiles()?.filter { it.name !in kept }?.forEach { it.deleteRecursively() }
    }

    private fun openFollowingRedirects(url: String, configure: (HttpURLConnection) -> Unit): HttpURLConnection {
        var current = url
        repeat(MAX_REDIRECT_HOPS) {
            val connection = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 30_000; instanceFollowRedirects = false
            }
            ViptvClientIdentity.headerFor(current)?.let { connection.setRequestProperty(VIPTV_CLIENT_HEADER, it) }
            configure(connection)
            val code = try { connection.responseCode } catch (error: IOException) { connection.disconnect(); throw error }
            if (code !in 300..399) return connection
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            if (location == null) throw IOException("Update redirect without Location: $current")
            current = resolveUpdateUrl(current, location.trim())
            if (!isAllowedUpdateUrl(current)) throw IOException("Update redirect blocked: $location")
        }
        throw IOException("Too many update redirects: $url")
    }

    private companion object { const val MAX_FEED_BYTES = 64 * 1024; const val MAX_REDIRECT_HOPS = 5 }
}

private fun InputStream.readAtMost(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (out.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (count < 0) break
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}

fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
