package org.viptv.app

import org.brotli.dec.BrotliInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import kotlin.io.path.*
import kotlin.test.*

class WebPrecompressTest {
    @Test fun distributionSiblingsDecompressToOriginalsAndSkipNonTargets() {
        val directory = Files.createTempDirectory("viptv-web-precompress")
        try {
            val textTargets = mapOf(
                "index.html" to "<!doctype html><div id=\"viptv-ui-layer\"></div>".repeat(40),
                "composeApp.js" to "function startApp(){return 1}\n".repeat(200),
                "module.mjs" to "export const answer = 42;\n".repeat(120),
                "app.css" to "body{margin:0}\n".repeat(120),
                "manifest.json" to "{\"name\":\"VIPTV\"}".repeat(80),
                "logo.svg" to "<svg xmlns=\"http://www.w3.org/2000/svg\">${"<rect/>".repeat(80)}</svg>",
            )
            val wasm = byteArrayOf(0, 0x61, 0x73, 0x6d, 1, 0, 0, 0) + ByteArray(8192) { (it % 7).toByte() }
            directory.resolve("bundle.wasm").writeBytes(wasm)
            textTargets.forEach { (name, text) -> directory.resolve(name).writeText(text) }
            directory.resolve("assets").createDirectory()
            directory.resolve("assets/nested.js").writeText("export default 1\n".repeat(90))
            val skipped = mapOf(
                "poster.png" to ByteArray(2048) { 9 },
                "font.woff2" to ByteArray(2048) { 8 },
                "precompressed.js.br" to ByteArray(32) { 1 },
                "precompressed.js.gz" to ByteArray(32) { 2 },
            )
            skipped.forEach { (name, bytes) -> directory.resolve(name).writeBytes(bytes) }

            val script = File(
                System.getProperty("viptv.precompressWebScript")
                    ?: File(System.getProperty("user.dir")).resolveSibling("tools/precompress-web.mjs").absolutePath
            )
            assertTrue(script.isFile, "missing ${script.absolutePath}")
            val process = ProcessBuilder(nodeExecutable(), script.absolutePath, directory.toString())
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            assertEquals(0, process.waitFor(), output)

            val root = directory.toFile()
            val originalTargets = root.walkTopDown()
                .filter { it.isFile }
                .filter { it.extension.lowercase() in setOf("wasm", "js", "mjs", "css", "json", "svg", "html") }
                .associate { it.relativeTo(root).path to it.readBytes() }
            assertEquals(8, originalTargets.size)
            for ((relative, original) in originalTargets) {
                assertContentEquals(original, directory.resolve(relative).readBytes(), "$relative original changed")
                for ((suffix, wrap) in listOf<Pair<String, (InputStream) -> InputStream>>(".br" to ::BrotliInputStream, ".gz" to ::GZIPInputStream)) {
                    val sibling = directory.resolve("$relative$suffix")
                    assertTrue(sibling.isRegularFile(), "missing $relative$suffix")
                    val decompressed = sibling.inputStream().use { input -> wrap(input).use { it.readBytes() } }
                    assertContentEquals(original, decompressed, "$relative$suffix mismatch")
                }
            }
            for ((name, bytes) in skipped) {
                assertContentEquals(bytes, directory.resolve(name).readBytes(), "$name changed")
                assertFalse(directory.resolve("$name.br").exists(), "unexpected $name.br")
                assertFalse(directory.resolve("$name.gz").exists(), "unexpected $name.gz")
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    private fun nodeExecutable(): String {
        System.getProperty("viptv.node")?.let { candidate ->
            File(candidate).takeIf { it.canExecute() }?.let { return it.absolutePath }
        }
        System.getenv("PATH").orEmpty().split(File.pathSeparator)
            .map { File(it, "node") }
            .firstOrNull { it.canExecute() }
            ?.let { return it.absolutePath }
        val gradleHome = File(System.getenv("GRADLE_USER_HOME") ?: File(System.getProperty("user.home"), ".gradle").path)
        return File(gradleHome, "nodejs").listFiles().orEmpty()
            .map { File(it, "bin/node") }
            .firstOrNull { it.canExecute() }
            ?.absolutePath
            ?: "node"
    }
}
