package org.viptv.app.state

internal interface ProfileMemory {
    fun forgetProfile(profile: String)
    fun clear()
}

internal fun <T> Map<String, T>.keepNewest(limit: Int): Map<String, T> =
    entries.drop((size - limit).coerceAtLeast(0)).associate { it.key to it.value }

internal fun <T> Map<String, T>.withoutOldest(): Map<String, T>? =
    if (isEmpty()) null else entries.drop(1).associate { it.key to it.value }

internal fun <T> trimToLength(initial: T, maxLength: Int, encode: (T) -> String, dropOldest: (T) -> T?): Pair<T, String> {
    var value = initial
    var encoded = encode(value)
    while (encoded.length > maxLength) {
        value = dropOldest(value) ?: break
        encoded = encode(value)
    }
    return value to encoded
}

internal fun ApplicationController.profileMemories(): List<ProfileMemory> = listOf(sourceMemory, seriesMemory)

internal suspend fun ApplicationController.forgetProfileMemory(profile: String) {
    profileMemories().forEach { it.forgetProfile(profile) }
    sessionStore.forgetProfileMemory(profile)
}

internal suspend fun ApplicationController.forgetAllDeviceMemory() {
    profileMemories().forEach { it.clear() }
    savedKids = false
    sessionStore.clearDeviceMemory()
}
