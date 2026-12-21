package org.viptv.app

import java.nio.file.Path

internal fun adoptNativeImageJavaHome(
    imageCode: String? = System.getProperty("org.graalvm.nativeimage.imagecode"),
    javaHome: String? = System.getProperty("java.home"),
    executable: String? = ProcessHandle.current().info().command().orElse(null),
): String? {
    if (imageCode != "runtime" || !javaHome.isNullOrEmpty() || executable == null) return null
    // Skiko loads ${java.home}/lib/libjawt.so, which a native image leaves unset.
    return Path.of(executable).toAbsolutePath().parent.toString().also { System.setProperty("java.home", it) }
}
