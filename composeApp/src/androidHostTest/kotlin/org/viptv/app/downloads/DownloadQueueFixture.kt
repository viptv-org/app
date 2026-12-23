package org.viptv.app.downloads

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.viptv.app.EngineRequests
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate

internal class DownloadQueueFixture(hosted: Boolean = false, val files: MemoryFiles = MemoryFiles(),
    kind: DownloadNetwork = DownloadNetwork.Unmetered) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val payload = ByteArray(300_000) { (it % 251).toByte() }
    val ranges = EngineRequests<String>()
    val network = MutableStateFlow(kind)
    val validated = MutableStateFlow(kind != DownloadNetwork.None)
    @Volatile var stall = true
    @Volatile var now = 1_000_000L

    private val client = HttpClient(MockEngine { request ->
        val range = request.headers[HttpHeaders.Range]
        ranges += range ?: "start"
        val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
        val headers = if (range == null) headersOf(HttpHeaders.ContentLength, payload.size.toString())
            else headersOf(HttpHeaders.ContentRange, "bytes $start-${payload.size - 1}/${payload.size}")
        val body = if (!stall) ByteReadChannel(payload.copyOfRange(start, payload.size)) else ByteChannel(autoFlush = true).also { channel ->
            scope.launch { channel.writeFully(payload.copyOfRange(start, (start + STALLED_AFTER).coerceAtMost(payload.size - 1))) }
        }
        respond(body, if (range == null) HttpStatusCode.OK else HttpStatusCode.PartialContent, headers)
    })

    val engine = DownloadEngine(files, client, network, scope, clock = { now }, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10,
        validated = validated, hosted = hosted).also { it.resolver = resolver }

    fun add(episode: Int = 1, smart: Boolean = false): String = engine.enqueue(listOf(DownloadRequest("p", card(episode), "Show", smart = smart))).single()
    fun state(id: String): DownloadState? = engine.record(id)?.state
    fun bytes(id: String): Int = files.bytes(engine.record(id)!!.fileName).size
    fun close() = scope.cancel()

    companion object {
        const val STALLED_AFTER = 100_000
        val source = SourceCandidate("s1", "addon", "Show.S01E01.1080p", quality_height = 1080, delivery = "http", source_fingerprint = "fp")
        val resolver = DownloadResolver { _, _ -> DownloadResolution(source, "https://media.test/file", emptyMap(), "video/mp4", null) }
        fun card(n: Int) = Card(MediaIdentity("tt1:1:$n", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, n.toLong())),
            provider_id = "catalog", title = "Episode $n", badges = emptyList(), parent_identity = MediaIdentity("tt1", "series", emptyList()))
    }
}
