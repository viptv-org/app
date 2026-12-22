package org.viptv.app

import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

class SystemThemeStartupTest {
    @Test fun theSystemThemeNeverWaitsForASessionBusThatDoesNotAnswer() {
        assumeTrue("Linux only", System.getProperty("os.name").orEmpty().startsWith("Linux"))
        val directory = Files.createTempDirectory("viptv-system-theme-test")
        val socket = directory.resolve("bus")
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        server.bind(UnixDomainSocketAddress.of(socket))
        thread(isDaemon = true, name = "viptv-system-theme-bus") {
            runCatching { server.accept() }.getOrNull()?.let { client ->
                Thread.sleep(30_000)
                client.close()
            }
        }
        val output = directory.resolve("probe.log")
        try {
            val process = ProcessBuilder(
                javaBin(), "-cp", System.getProperty("java.class.path"), "org.viptv.app.SystemThemeProbe",
            ).redirectErrorStream(true).redirectOutput(output.toFile()).apply {
                environment()["DBUS_SESSION_BUS_ADDRESS"] = "unix:path=$socket"
            }.start()
            val finished = process.waitFor(5, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            val log = output.toFile().readText()
            assertTrue(finished, "the system theme probe waited for a session bus that never answered: $log")
            assertEquals(0, process.exitValue(), log)
            assertTrue(log.contains("SYSTEM-THEME DARK"), log)
        } finally {
            server.close()
            directory.toFile().deleteRecursively()
        }
    }

    private fun javaBin() = java.io.File(System.getProperty("java.home"), "bin/java").path
}

object SystemThemeProbe {
    @JvmStatic fun main(args: Array<String>) {
        val started = System.nanoTime()
        val theme = Class.forName("org.jetbrains.skiko.SystemTheme_awtKt").getMethod("getCurrentSystemTheme").invoke(null)
        val millis = (System.nanoTime() - started) / 1_000_000
        println("SYSTEM-THEME $theme ${millis}ms")
    }
}
