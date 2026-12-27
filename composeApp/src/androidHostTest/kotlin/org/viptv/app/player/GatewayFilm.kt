package org.viptv.app.player

import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodec
import org.robolectric.shadows.ShadowMediaCodecList

// 96 s recorded from the gateway, served by its rule for a full disk: a part goes 12 s after the player read past it.
@UnstableApi
internal class GatewayFilm(private val served: ConcurrentHashMap<String, ByteArray>) {
    private val parts: List<ByteArray>
    private var read = 0
    val droppedMillis: Long get() = maxOf(0, read - KEPT_PARTS) * PART_MILLIS

    init {
        val files = ZipInputStream(checkNotNull(javaClass.getResourceAsStream("/gateway-film.zip"))).use { zip ->
            generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() }
        }
        parts = files.filterKeys { it.endsWith(".ts") }.toSortedMap().values.toList()
        serve()
    }

    fun follows(bufferedMillis: Long) {
        val now = (bufferedMillis / PART_MILLIS).toInt().coerceIn(read, parts.size)
        if (now > read) { read = now; serve() }
    }

    private fun serve() {
        val left = maxOf(0, read - KEPT_PARTS)..minOf(parts.lastIndex, read + PARTS_AHEAD)
        parts.indices.forEach { if (it in left) served["$it.ts"] = parts[it] else served.remove("$it.ts") }
        served["film.m3u8"] = ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:${left.first}\n" +
            left.joinToString("") { "#EXTINF:2.000000,\n$it.ts\n" } + if (left.last == parts.lastIndex) "#EXT-X-ENDLIST\n" else "").encodeToByteArray()
    }
}

internal fun decodesPictures() {
    ShadowMediaCodecList.addCodec(MediaCodecInfoBuilder.newBuilder().setName(PICTURE_DECODER).setCapabilities(
        MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 64, 36))
            .setColorFormats(intArrayOf(CodecCapabilities.COLOR_FormatYUV420Flexible))
            .setProfileLevels(arrayOf(CodecProfileLevel().apply { profile = CodecProfileLevel.AVCProfileBaseline; level = CodecProfileLevel.AVCLevel51 }))
            .build()).build())
    ShadowMediaCodec.addDecoder(PICTURE_DECODER, ShadowMediaCodec.CodecConfig(200_000, 64) { encoded, decoded ->
        encoded.position(encoded.limit()); decoded.put(ByteArray(8))
    })
}

private const val PICTURE_DECODER = "test.avc.decoder"
private const val PART_MILLIS = 2_000L
private const val KEPT_PARTS = 6
private const val PARTS_AHEAD = 20
