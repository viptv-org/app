package org.viptv.app.connection

import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.Url
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import org.viptv.app.version.BuildVersion

const val VIPTV_CLIENT_HEADER = "X-VIPTV-Client"

enum class ClientPlatform(val wire: String) {
    AndroidPhone("android-phone"),
    AndroidTv("android-tv"),
    DesktopWindows("desktop-windows"),
    DesktopMacos("desktop-macos"),
    DesktopLinux("desktop-linux"),
    Ios("ios"),
    Web("web"),
}

internal expect fun defaultClientPlatform(): ClientPlatform

internal val ClientPlatform.isNativeDesktop: Boolean
    get() = this == ClientPlatform.DesktopLinux || this == ClientPlatform.DesktopMacos || this == ClientPlatform.DesktopWindows

object ViptvClientIdentity {
    private val identity = atomic<String?>(null)
    private val installed = atomic<ClientPlatform?>(null)
    private val origins = atomic(emptySet<String>())

    val value: String get() = identity.value ?: clientIdentity(defaultClientPlatform(), BuildVersion.name)
    val platform: ClientPlatform get() = installed.value ?: defaultClientPlatform()

    fun install(platform: ClientPlatform, version: String) {
        installed.value = platform
        identity.value = clientIdentity(platform, version)
        BuildVersion.install(version)
    }

    internal fun registerServer(origin: String) {
        val key = originKey(origin) ?: return
        origins.update { it + key }
    }

    fun headerFor(url: String): String? = originKey(url)?.takeIf { it in origins.value }?.let { value }

    fun servesFromViptv(url: String): Boolean = originKey(url)?.let { it in origins.value } == true

    internal fun servesFromViptv(url: Url): Boolean = originKey(url) in origins.value
}

internal fun clientIdentity(platform: ClientPlatform, version: String): String {
    val clean = version.filter { it.isLetterOrDigit() && it.code < 128 || it in ".+-" }.take(40)
    return platform.wire + "/" + clean.ifEmpty { "unknown" }
}

private fun originKey(url: String): String? = try {
    originKey(Url(url))
} catch (_: Exception) {
    null
}

private fun originKey(url: Url): String = "${url.protocol.name}://${url.host.lowercase()}:${url.port}"

private val ViptvClientHeader = createClientPlugin("ViptvClientHeader") {
    on(Send) { request ->
        val value = ViptvClientIdentity.headerFor(request.url.buildString())
        if (value == null) request.headers.remove(VIPTV_CLIENT_HEADER) else request.headers[VIPTV_CLIENT_HEADER] = value
        proceed(request)
    }
}

fun HttpClientConfig<*>.sendViptvClientHeader() {
    install(ViptvClientHeader)
}
