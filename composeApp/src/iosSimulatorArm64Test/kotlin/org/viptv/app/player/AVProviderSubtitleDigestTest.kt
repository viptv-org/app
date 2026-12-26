package org.viptv.app.player

import kotlin.test.Test
import kotlin.test.assertEquals

class AVProviderSubtitleDigestTest {
    @Test fun captionBytesUseTheSameSha256DigestAsOtherRenderers() {
        val bytes = "canonical caption".encodeToByteArray()
        assertEquals("5cbfae5b241adda7f012cad8a4ca286864192ecb636fec8d5ff76dbd478dfbc2", iosCaptionDigest(bytes))
    }
}
