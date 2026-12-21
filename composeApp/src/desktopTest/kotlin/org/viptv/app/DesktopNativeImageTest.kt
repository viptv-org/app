package org.viptv.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopNativeImageTest {
    @Test
    fun jvmKeepsItsJavaHome() {
        assertNull(adoptNativeImageJavaHome(imageCode = null, javaHome = null, executable = "/opt/viptv/bin/java"))
    }

    @Test
    fun nativeImageWithJavaHomeIsLeftAlone() {
        assertNull(adoptNativeImageJavaHome(imageCode = "runtime", javaHome = "/opt/jdk", executable = "/opt/viptv/viptv"))
    }

    @Test
    fun nativeImageUsesTheExecutableDirectory() {
        val before = System.getProperty("java.home")
        try {
            assertEquals("/opt/viptv", adoptNativeImageJavaHome(imageCode = "runtime", javaHome = null, executable = "/opt/viptv/viptv"))
            assertEquals("/opt/viptv", System.getProperty("java.home"))
        } finally {
            System.setProperty("java.home", before)
        }
    }
}
