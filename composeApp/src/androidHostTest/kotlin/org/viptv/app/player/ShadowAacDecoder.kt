package org.viptv.app.player

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodec
import org.robolectric.shadows.ShadowMediaCodecList
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import org.viptv.app.RecordedList

internal fun decodeAac() = ShadowMediaCodecList.addCodec(MediaCodecInfoBuilder.newBuilder().setName(DECODER)
    .setCapabilities(MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
        .setMediaFormat(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 8000, 1))
        .setProfileLevels(arrayOf(MediaCodecInfo.CodecProfileLevel().apply { profile = MediaCodecInfo.CodecProfileLevel.AACObjectLC })).build())
    .build())

internal class FailingDecoder {
    private val failures = AtomicInteger()
    @Volatile private var code = 0
    @Volatile private var second: Int? = null

    init {
        ShadowMediaCodec.addDecoder(DECODER, ShadowMediaCodec.CodecConfig(BUFFER_BYTES, BUFFER_BYTES) { encoded, decoded ->
            if (failsAt(encoded) && failures.getAndUpdate { maxOf(0, it - 1) } > 0) throw error()
            decoded.put(encoded)
        })
    }

    fun fails(times: Int = 1, code: Int = 0, second: Int? = null) { this.code = code; this.second = second; failures.set(times) }

    private fun failsAt(encoded: ByteBuffer): Boolean {
        val second = second ?: return true
        val start = encoded.position()
        return encoded.remaining() > 1 && (encoded.get(start).toInt() shl 8) + (encoded.get(start + 1).toInt() and 0xFF) == second
    }

    private fun error(): MediaCodec.CodecException = ReflectionHelpers.callConstructor(MediaCodec.CodecException::class.java,
        ClassParameter.from(Int::class.javaPrimitiveType, code), ClassParameter.from(Int::class.javaPrimitiveType, 0),
        ClassParameter.from(String::class.java, "failed"))
}

internal class HeardSeconds {
    private val seconds = RecordedList<Int>()

    init {
        ShadowMediaCodec.addDecoder(DECODER, ShadowMediaCodec.CodecConfig(BUFFER_BYTES, BUFFER_BYTES) { encoded, decoded ->
            if (encoded.remaining() > 1) seconds += (encoded.get(encoded.position()).toInt() and 0xFF shl 8) + (encoded.get(encoded.position() + 1).toInt() and 0xFF)
            decoded.put(encoded)
        })
    }

    fun all() = seconds.snapshot()
    fun forget() = seconds.clear()
}

private const val DECODER = "test.aac.decoder"
private const val BUFFER_BYTES = 4_096
