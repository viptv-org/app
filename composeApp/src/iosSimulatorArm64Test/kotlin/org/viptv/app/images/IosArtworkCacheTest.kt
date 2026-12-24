package org.viptv.app.images

import coil3.PlatformContext
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import kotlin.test.*

class IosArtworkCacheTest {
    @Test fun artworkCacheSitsUnderTheAppCachesDirectory() {
        val caches = (NSFileManager.defaultManager.URLsForDirectory(NSCachesDirectory, NSUserDomainMask).firstOrNull() as? NSURL)?.path
        assertNotNull(caches)
        assertEquals("$caches/images", imageCacheDirectory(PlatformContext.INSTANCE)?.toString())
    }

    @Test fun theAppLoaderBuildsTheArtworkDiskCache() {
        val directory = assertNotNull(imageCacheDirectory(PlatformContext.INSTANCE))
        val loader = buildImageLoader(PlatformContext.INSTANCE, diagnostics = null)
        try {
            val cache = assertNotNull(loader.diskCache, "iOS artwork must be cached on disk")
            assertEquals(directory, cache.directory)
            assertEquals(256L * 1024 * 1024, cache.maxSize)
        } finally {
            loader.shutdown()
        }
    }
}
