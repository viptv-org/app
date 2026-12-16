package org.viptv.app.images

import coil3.EventListener
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.request.*
import kotlin.time.TimeSource
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update

// Optional QA timings contain no image URLs, tokens or account data.
internal class ImageDiagnostics(private val report: (String) -> Unit) : EventListener() {
    private val started = TimeSource.Monotonic.markNow()
    private var fetching = started
    private var decoding = started
    private var fetchMillis = 0L
    private var decodeMillis = 0L
    override fun fetchStart(request: ImageRequest, fetcher: Fetcher, options: Options) { fetching = TimeSource.Monotonic.markNow() }
    override fun fetchEnd(request: ImageRequest, fetcher: Fetcher, options: Options, result: FetchResult?) { fetchMillis = fetching.elapsedNow().inWholeMilliseconds }
    override fun decodeStart(request: ImageRequest, decoder: Decoder, options: Options) { decoding = TimeSource.Monotonic.markNow() }
    override fun decodeEnd(request: ImageRequest, decoder: Decoder, options: Options, result: DecodeResult?) { decodeMillis = decoding.elapsedNow().inWholeMilliseconds }
    override fun onSuccess(request: ImageRequest, result: SuccessResult) {
        report("total_ms=${started.elapsedNow().inWholeMilliseconds} fetch_ms=$fetchMillis decode_ms=$decodeMillis source=${result.dataSource} size=${result.image.width}x${result.image.height}")
    }
    override fun onError(request: ImageRequest, result: ErrorResult) {
        ImageFailureLog.onError(request, result)
        report("total_ms=${started.elapsedNow().inWholeMilliseconds} error=${result.throwable::class.simpleName}")
    }
}

// One line per source host and error type; never the path, query or message, which can carry tokens.
internal object ImageFailureLog : EventListener() {
    private val reported = atomic(emptySet<String>())
    override fun onError(request: ImageRequest, result: ErrorResult) {
        val line = imageFailureLine(request.data, result.throwable)
        var first = false
        reported.update { seen -> first = line !in seen; if (first) seen + line else seen }
        if (first) logImageFailure(line)
    }
}

internal fun imageFailureLine(data: Any?, error: Throwable): String {
    val text = data?.toString().orEmpty()
    val source = when {
        text.startsWith("https://") || text.startsWith("http://") -> text.substringAfter("://").substringBefore('/').substringBefore('?').substringAfter('@')
        else -> text.substringBefore(':', "local").ifEmpty { "local" }.take(16)
    }
    return "image failed host=$source error=${error::class.simpleName ?: "Throwable"}"
}
