package org.viptv.app.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import android.net.Uri
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertNull

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class Media3FailureDetailTest {
    @Test fun aRendererFailureNamesTheRendererAndFormat() {
        val format = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setCodecs("avc1.64001f").setWidth(1920).setHeight(1080).build()
        val error = ExoPlaybackException.createForRenderer(IllegalStateException("codec"), "MediaCodecVideoRenderer", 0, format,
            C.FORMAT_HANDLED, false, PlaybackException.ERROR_CODE_DECODING_FAILED)
        val detail = media3FailureDetail(error)
        assertEquals("ERROR_CODE_DECODING_FAILED", detail.code)
        assertNull(detail.status)
        assertEquals("renderer=MediaCodecVideoRenderer;format=video/avc;codecs=avc1.64001f;size=1920x1080;cause=IllegalStateException", detail.detail)
    }

    @Test fun aSourceFailureCarriesTheHttpStatusAndRootCause() {
        val response = HttpDataSource.InvalidResponseCodeException(404, "Not Found", null, emptyMap(),
            DataSpec(Uri.parse("https://gateway.example/segment.ts")), ByteArray(0))
        val error = ExoPlaybackException.createForSource(response, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        val detail = media3FailureDetail(error)
        assertEquals("ERROR_CODE_IO_BAD_HTTP_STATUS", detail.code)
        assertEquals(404, detail.status)
        assertEquals("cause=InvalidResponseCodeException", detail.detail)
    }

    @Test fun aStuckPlaylistNamesItsException() {
        class PlaylistStuckException : IOException()
        val detail = media3FailureDetail(ExoPlaybackException.createForSource(PlaylistStuckException(), PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        assertEquals("ERROR_CODE_IO_UNSPECIFIED", detail.code)
        assertEquals("cause=PlaylistStuckException", detail.detail)
    }
}
