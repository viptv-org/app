package org.viptv.app.images

import kotlin.test.Test
import kotlin.test.assertEquals

class ImageFailureLineTest {
    @Test fun namesTheHostAndErrorWithoutPathQueryOrCredentials() {
        assertEquals("image failed host=wsrv.nl error=IllegalStateException",
            imageFailureLine("https://wsrv.nl/?url=https%3A%2F%2Fimages.metahub.space%2Fposter%2Ftt1&token=secret", IllegalStateException("https://wsrv.nl/?token=secret")))
        assertEquals("image failed host=images.metahub.space error=IOException",
            imageFailureLine("https://user:pass@images.metahub.space/poster/small/tt1/img", java.io.IOException()))
        assertEquals("image failed host=file error=IOException", imageFailureLine("file:///data/cache/a.png", java.io.IOException()))
    }
}
