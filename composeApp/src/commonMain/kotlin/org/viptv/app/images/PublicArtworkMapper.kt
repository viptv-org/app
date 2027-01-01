package org.viptv.app.images

import coil3.Uri
import coil3.map.Mapper
import coil3.request.Options
import coil3.size.Dimension
import coil3.toUri
import io.ktor.http.Url
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.encodeURLParameter
import org.viptv.app.connection.ViptvClientIdentity

internal class PublicArtworkMapper : Mapper<String, Uri> {
    override fun map(data: String, options: Options): Uri? {
        val width = options.size.width
        if (width is Dimension.Pixels) {
            proxiedArtworkShape(data)?.let { aspect ->
                val height = (options.size.height as? Dimension.Pixels)?.px ?: 0
                return aspect.fit(data, width.px, height).toUri()
            }
        }
        return publicArtworkUrl(data).takeIf { it != data }?.toUri()
    }
}

// Compose Resources and File.toURI() write Windows paths as file:/C:/..., which Coil has no fetcher for; file:///C:/... works.
internal class DriveLetterFileUriMapper : Mapper<String, Uri> {
    override fun map(data: String, options: Options): Uri? =
        if (driveLetterFileUri.containsMatchIn(data)) data.replaceFirst("file:/", "file:///").toUri() else null
}

private val driveLetterFileUri = Regex("^file:/[A-Za-z]:/")

internal fun publicArtworkUrl(value: String): String {
    if (!isPublicArtwork(value)) return value
    // No background or flatten option: the caller owns the background color.
    return "$IMAGE_SERVICE?url=${value.encodeURLParameter()}&output=webp&q=90"
}

private const val IMAGE_SERVICE = "https://wsrv.nl/"

private val publicArtworkHosts = setOf("images.metahub.space", "episodes.metahub.space", "live.metahub.space",
    "image.tmdb.org", "artworks.thetvdb.com", "assets.fanart.tv", "i.imgur.com", "simkl.in")

private fun isPublicArtwork(value: String): Boolean {
    if (!value.startsWith("https://") || value.startsWith(IMAGE_SERVICE)) return false
    val url = runCatching { Url(value) }.getOrNull() ?: return false
    return url.host in publicArtworkHosts && url.port == 443 && url.user == null && url.password == null &&
        url.encodedQuery.isEmpty() && url.fragment.isEmpty()
}

internal fun sizedArtwork(url: String?, widthPx: Int, heightPx: Int): String? {
    if (url.isNullOrBlank()) return null
    return proxiedArtworkShape(url)?.fit(url, widthPx, heightPx)
        ?: serviceArtwork(url, widthPx, heightPx, blur = null) ?: url
}

internal fun signedOutArtwork(url: String?, widthPx: Int, heightPx: Int): String? = url
    ?.takeIf { address -> serviceRequest(address)?.let { isPublicArtwork(it.source) } == true }
    ?.let { serviceArtwork(it, widthPx, heightPx, blur = null) }

internal fun blurredArtwork(url: String?, widthPx: Int, heightPx: Int, blur: Int): String? =
    if (url.isNullOrBlank()) null else serviceArtwork(url, widthPx, heightPx, blur)

internal fun runtimeBlurSource(url: String?): String? =
    if (url != null && proxiedArtworkShape(url) != null) "$url?w=$RUNTIME_BLUR_WIDTH" else url

private const val RUNTIME_BLUR_WIDTH = 48

private const val PROXY_ARTWORK_PATH = "/api/images/simkl/"

private class ArtworkAspect(private val width: Long, private val height: Long) {
    fun fit(url: String, widthPx: Int, heightPx: Int): String {
        val coverWidth = (heightPx.coerceAtLeast(0) * width + height - 1) / height
        val requested = maxOf(widthPx.toLong(), coverWidth).coerceIn(1, 3840)
        return "$url?w=$requested"
    }
}

private val proxyArtworkAspect = mapOf("posters" to ArtworkAspect(2, 3), "fanart" to ArtworkAspect(16, 9),
    "episodes" to ArtworkAspect(16, 9))

private fun proxiedArtworkShape(url: String): ArtworkAspect? {
    if (PROXY_ARTWORK_PATH !in url || '?' in url || '#' in url) return null
    val path = when {
        url.startsWith(PROXY_ARTWORK_PATH) -> url
        url.startsWith("https://") || url.startsWith("http://") ->
            runCatching { Url(url) }.getOrNull()?.takeIf { ViptvClientIdentity.servesFromViptv(it) }?.encodedPath ?: return null
        else -> return null
    }
    if (!path.startsWith(PROXY_ARTWORK_PATH)) return null
    return proxyArtworkAspect[path.removePrefix(PROXY_ARTWORK_PATH).substringBefore('/')]
}

private fun serviceArtwork(url: String, widthPx: Int, heightPx: Int, blur: Int?): String? {
    val request = serviceRequest(url) ?: return null
    val width = widthPx.coerceIn(64, 3840)
    val height = heightPx.coerceIn(64, 2160)
    val params = request.params
    return buildString {
        append(IMAGE_SERVICE).append("?url=").append(largestSimklUrl(request.source).encodeURLParameter())
        // Preserve server parameter order in Coil's cache key when replacing the slot dimensions.
        for ((key, value) in params) {
            if (key == "dpr" || (key == "blur" && blur != null)) continue
            append('&').append(key).append('=')
            when (key) {
                "w" -> append(width)
                "h" -> append(height)
                else -> append(value.encodeURLParameter())
            }
        }
        if ("w" !in params) append("&w=").append(width)
        if ("h" !in params) append("&h=").append(height)
        if ("fit" !in params) append("&fit=cover")
        if ("we" !in params) append("&we=1")
        if ("output" !in params) append("&output=webp")
        if ("q" !in params) append("&q=82")
        if (blur != null) append("&blur=").append(blur)
    }
}

private class ServiceRequest(val source: String, val params: Map<String, String>)

private fun serviceRequest(url: String): ServiceRequest? {
    if (!url.startsWith(IMAGE_SERVICE)) return if (isPublicArtwork(url)) ServiceRequest(url, emptyMap()) else null
    if (url.contains('#')) return null
    var source: String? = null
    val params = linkedMapOf<String, String>()
    // The server writes the source unencoded, so a source with its own query spans several `&` segments.
    for (segment in url.substringAfter('?', "").split('&').filter { it.isNotEmpty() }) {
        val key = segment.substringBefore('=')
        val value = segment.substringAfter('=', "")
        when {
            key == "url" -> source = if (value.startsWith("https://")) value else value.decodeURLQueryComponent()
            key in serviceParameters -> params[key] = value.decodeURLQueryComponent()
            source != null -> source += "&$segment"
        }
    }
    // Already on its way to the service, so any plain https source may be re-requested at the slot's size.
    val parsed = source?.takeIf { it.startsWith("https://") }?.let { runCatching { Url(it) }.getOrNull() } ?: return null
    if (parsed.user != null || parsed.password != null) return null
    return ServiceRequest(source, params)
}

// Only wsrv.nl's documented parameters are the service's; every other segment belongs to the source URL.
private val serviceParameters = setOf("w", "h", "dpr", "fit", "we", "a", "fpx", "fpy", "cx", "cy", "cw", "ch",
    "precrop", "trim", "mask", "mtrim", "mbg", "flip", "flop", "ro", "bg", "cbg", "blur", "sharp", "sharpf", "sharpj",
    "con", "sat", "hue", "bri", "gam", "mod", "tint", "filter", "output", "q", "l", "af", "il", "n", "page",
    "default", "filename", "maxage", "encoding")

private fun largestSimklUrl(url: String): String {
    if (!url.startsWith("https://simkl.in/")) return url
    val match = simklImage.matchEntire(url) ?: return url
    val (folder, path, size, extension) = match.destructured
    val largest = when (folder) {
        "posters" -> "m".takeIf { size in setOf("s", "cm", "c", "ca") }
        "fanart" -> "medium".takeIf { size in setOf("w", "mobile") }
        "episodes" -> "w".takeIf { size in setOf("m", "c") }
        else -> null
    } ?: return url
    return "https://simkl.in/$folder/${path}_$largest.$extension"
}

private val simklImage = Regex("""https://simkl\.in/(posters|fanart|episodes)/([A-Za-z0-9/]+)_([a-z0-9]+)\.(webp|jpg)""")
