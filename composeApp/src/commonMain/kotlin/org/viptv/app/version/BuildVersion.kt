package org.viptv.app.version

import kotlinx.atomicfu.atomic

object BuildVersion {
    private val installed = atomic<String?>(null)

    val name: String get() = installed.value ?: packagedBuildVersion() ?: UNKNOWN_BUILD_VERSION

    val displayName: String get() = display(null)

    val displayLine: String get() = displayLine(null)

    fun displayLine(version: String?): String = display(version).let { if (it == DEVELOPMENT_BUILD) it else "Version $it" }

    fun display(version: String?): String =
        (version ?: name).trim().takeIf { it.isNotEmpty() && it != UNKNOWN_BUILD_VERSION } ?: DEVELOPMENT_BUILD

    internal fun install(version: String) {
        installed.value = version.trim().takeIf(String::isNotEmpty)
    }
}

internal const val UNKNOWN_BUILD_VERSION = "0.1.0+unknown"

private const val DEVELOPMENT_BUILD = "Development build"

internal expect fun packagedBuildVersion(): String?
