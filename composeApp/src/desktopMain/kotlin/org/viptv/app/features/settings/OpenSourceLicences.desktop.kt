package org.viptv.app.features.settings

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.viptv.app.player.mpv.MpvRuntime

internal actual fun licenceBuild() = LicenceBuild.Desktop

private val runtimeVersionLine = Regex("""(?i)^\s*(mpv|ffmpeg|libass|harfbuzz|zimg|libplacebo|dav1d|libunibreak|libxml2)\b(?:\s+version:)?\s+v?([0-9][^\s]*)""")

private object RuntimeManifest {
    val sourceVersions: List<String> by lazy {
        val name = System.getProperty("os.name").orEmpty()
        val os = when {
            name.startsWith("Windows") -> "win32"
            name.startsWith("Mac") -> "darwin"
            else -> "linux"
        }
        val arch = System.getProperty("os.arch").orEmpty().lowercase().let { if (it == "aarch64" || it == "arm64") "aarch64" else "x86-64" }
        val raw = MpvRuntime::class.java.getResourceAsStream("/mpv-runtime/$os-$arch/manifest.json")?.use { it.readBytes() }
            ?: return@lazy emptyList()
        runCatching {
            Json.parseToJsonElement(raw.decodeToString()).jsonObject.getValue("source_versions").jsonArray
                .map { it.jsonPrimitive.content }
        }.getOrDefault(emptyList())
    }
}

internal actual fun licenceRuntimeVersions(): Map<String, String> = buildMap {
    for (line in RuntimeManifest.sourceVersions) {
        val match = runtimeVersionLine.find(line) ?: continue
        val key = match.groupValues[1].lowercase()
        if (key !in this) put(key, match.groupValues[2].trimEnd('.', ',', ')'))
    }
}
