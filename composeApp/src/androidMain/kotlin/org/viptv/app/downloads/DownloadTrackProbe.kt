package org.viptv.app.downloads

import android.media.MediaExtractor
import android.media.MediaFormat

internal object MediaExtractorProbe : DownloadProbe {
    override fun tracks(path: String): List<DownloadTrack> = formats(path) { formats ->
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
