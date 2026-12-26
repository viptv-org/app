package org.viptv.app.downloads

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.RandomAccessFile

internal object MediaExtractorProbe : DownloadProbe {
    // MediaExtractor leaves Matroska subtitle tracks out of its list.
    override suspend fun tracks(path: String): ProbedTracks =
        listedTracks(path)?.let { ProbedTracks(it, subtitlesListed = true) } ?: ProbedTracks(extractorTracks(path))

    private suspend fun listedTracks(path: String): List<DownloadTrack>? = RandomAccessFile(path, "r").use { file ->
        containerTracks { offset, count -> file.range(offset, count) }
    }

    private fun extractorTracks(path: String): List<DownloadTrack> = formats(path) { formats ->
        formats.mapNotNull { format ->
            val kind = downloadTrackKind(format.getString(MediaFormat.KEY_MIME)) ?: return@mapNotNull null
            val language = if (format.containsKey(MediaFormat.KEY_LANGUAGE)) format.getString(MediaFormat.KEY_LANGUAGE) else null
            DownloadTrack(kind, downloadTrackLanguage(language), null, embedded = true)
        }
    }

    override fun durationMillis(path: String): Long? = formats(path) { formats ->
        formats.filter { it.containsKey(MediaFormat.KEY_DURATION) }.maxOfOrNull { it.getLong(MediaFormat.KEY_DURATION) / 1_000 }
    }

    private fun <T> formats(path: String, read: (List<MediaFormat>) -> T): T {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(path)
            return read((0 until extractor.trackCount).map(extractor::getTrackFormat))
        } finally {
            extractor.release()
        }
    }
}

internal fun RandomAccessFile.range(offset: Long, count: Int): ByteArray {
    val bytes = ByteArray(minOf(count.toLong(), (length() - offset).coerceAtLeast(0)).toInt())
    seek(offset)
    readFully(bytes)
    return bytes
}
