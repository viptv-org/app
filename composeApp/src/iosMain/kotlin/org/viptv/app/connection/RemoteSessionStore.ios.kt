package org.viptv.app.connection

import kotlinx.cinterop.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import platform.CoreFoundation.*
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSData
import platform.Foundation.NSUserDefaults
import platform.Security.*

private const val SESSION_SERVICE = "viptv.remote.session"
private const val SESSION_ACCOUNT = "viptv.session"
private const val LEGACY_DEFAULTS_KEY = "viptv.remote.session"
private const val KIDS_LAST_KEY = "viptv.kids-profile-last.v1"
private val sessionCodec = Json { ignoreUnknownKeys = true; encodeDefaults = true }

internal interface SessionVault {
    fun read(): String?
    fun write(raw: String)
    fun clear()
}

internal object KeychainSessionVault : SessionVault {
    override fun read(): String? = keychainRead()
    override fun write(raw: String) = keychainWrite(raw)
    override fun clear() = keychainDelete()
}

internal class IOSRemoteSessionStore(internal val vault: SessionVault = KeychainSessionVault) : RemoteSessionStore {
    override suspend fun read(): SavedRemoteSession? {
        vault.read()?.let { raw -> decodeSession(raw)?.let { return it } }
        val legacy = NSUserDefaults.standardUserDefaults.stringForKey(LEGACY_DEFAULTS_KEY) ?: return null
        val session = decodeSession(legacy) ?: return null
        try {
            vault.write(sessionCodec.encodeToString(session))
            NSUserDefaults.standardUserDefaults.removeObjectForKey(LEGACY_DEFAULTS_KEY)
        } catch (_: Exception) { }
        return session
    }

    override suspend fun save(session: SavedRemoteSession) {
        vault.write(sessionCodec.encodeToString(session))
        NSUserDefaults.standardUserDefaults.removeObjectForKey(LEGACY_DEFAULTS_KEY)
    }

    override suspend fun clear() {
        vault.clear()
        NSUserDefaults.standardUserDefaults.removeObjectForKey(LEGACY_DEFAULTS_KEY)
    }

    override suspend fun kidsProfileLast(): Boolean? = NSUserDefaults.standardUserDefaults.stringForKey(KIDS_LAST_KEY)?.let { it != "false" }

    override suspend fun saveKidsProfileLast(kids: Boolean) { NSUserDefaults.standardUserDefaults.setObject(kids.toString(), KIDS_LAST_KEY) }
}

private fun decodeSession(raw: String): SavedRemoteSession? {
    runCatching { sessionCodec.decodeFromString<SavedRemoteSession>(raw) }.getOrNull()?.let { return it }
    val parts = raw.split('\n', limit = 2)
    if (parts.size != 2) return null
    return SavedRemoteSession(origin = parts[0], refreshToken = parts[1])
}

@OptIn(ExperimentalForeignApi::class)
private fun cfString(text: String): CFStringRef? =
    CFStringCreateWithCString(kCFAllocatorDefault, text, kCFStringEncodingUTF8)

@OptIn(ExperimentalForeignApi::class)
private fun keychainQuery(data: CFDataRef? = null, returnData: Boolean = false): CFMutableDictionaryRef? {
    val service = cfString(SESSION_SERVICE)
    val account = cfString(SESSION_ACCOUNT)
    val query = CFDictionaryCreateMutable(
        kCFAllocatorDefault,
        0,
        kCFTypeDictionaryKeyCallBacks.ptr,
        kCFTypeDictionaryValueCallBacks.ptr,
    )
    CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
    CFDictionaryAddValue(query, kSecAttrService, service)
    CFDictionaryAddValue(query, kSecAttrAccount, account)
    if (data != null) CFDictionaryAddValue(query, kSecValueData, data)
    if (returnData) {
        CFDictionaryAddValue(query, kSecReturnData, kCFBooleanTrue)
        CFDictionaryAddValue(query, kSecMatchLimit, kSecMatchLimitOne)
    }
    CFRelease(service)
    CFRelease(account)
    return query
}

@OptIn(ExperimentalForeignApi::class)
private fun keychainWrite(raw: String) {
    val bytes = raw.encodeToByteArray()
    val data = bytes.usePinned { pinned ->
        CFDataCreate(kCFAllocatorDefault, pinned.addressOf(0).reinterpret<UByteVar>(), bytes.size.toLong())
    }
    val deleteQuery = keychainQuery()
    SecItemDelete(deleteQuery)
    CFRelease(deleteQuery)
    val addQuery = keychainQuery(data = data)
    CFDictionaryAddValue(addQuery, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
    val status = SecItemAdd(addQuery, null)
    CFRelease(addQuery)
    CFRelease(data)
    check(status == errSecSuccess) { "Keychain session save failed: $status" }
}

@OptIn(ExperimentalForeignApi::class)
private fun keychainRead(): String? = memScoped {
    val result = alloc<CFTypeRefVar>()
    val query = keychainQuery(returnData = true)
    val status = SecItemCopyMatching(query, result.ptr)
    CFRelease(query)
    if (status != errSecSuccess) return@memScoped null
    val data = result.value ?: return@memScoped null
    (CFBridgingRelease(data) as? NSData)?.let { stored ->
        val length = stored.length.toInt()
        val text = if (length == 0) ByteArray(0) else stored.bytes?.readBytes(length)
        text?.decodeToString()
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun keychainDelete() {
    val query = keychainQuery()
    SecItemDelete(query)
    CFRelease(query)
}

actual fun remoteSessionStore(): RemoteSessionStore = IOSRemoteSessionStore(KeychainSessionVault)
