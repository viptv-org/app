package org.viptv.app.connection

internal actual fun deviceDisplayName(): String = System.getProperty("os.name").orEmpty().let {
    when {
        it.startsWith("Windows") -> "Windows computer"
        it.startsWith("Mac") -> "Mac"
        else -> "Linux computer"
    }
}
