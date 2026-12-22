package org.viptv.app.version

import kotlinx.atomicfu.atomic

object BuildVersion {
    private val installed = atomic<String?>(null)

    val name: String get() = installed.value ?: packagedBuildVersion() ?: UNKNOWN_BUILD_VERSION

    internal fun install(version: String) {
        installed.value = version.trim().takeIf(String::isNotEmpty)
    }
}

internal const val UNKNOWN_BUILD_VERSION = "0.1.0+unknown"

internal expect fun packagedBuildVersion(): String?
