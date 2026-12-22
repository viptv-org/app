package org.viptv.app.downloads

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.viptv.app.RecordedList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RemoteTracksTest {
    private val tracks = listOf(DownloadTrack("audio", "jpn", null, true), DownloadTrack("subtitle", "chi", null, true))
    private val file = MatroskaFile.of(*tracks.toTypedArray(), media = 500_000)

    @Test fun onlyTheStartOfTheFileIsRead() = realTime {
        val ranges = RecordedList<String?>()
        val client = HttpClient(MockEngine { request ->
            ranges += request.headers[HttpHeaders.Range]
            assertEquals("x", request.headers["Referer"])
            val (from, to) = request.headers[HttpHeaders.Range]!!.removePrefix("bytes=").split('-').map { it.toInt() }
            respond(file.copyOfRange(from, minOf(to + 1, file.size)), HttpStatusCode.PartialContent)
        })
        assertEquals(tracks, remoteTracks(client, "https://media.test/a", mapOf("Referer" to "x")))
        assertEquals(listOf<String?>("bytes=0-65535"), ranges.toList())
    }

    @Test fun aServerWithoutRangesOrAnErrorIsUnknown() = realTime {
        assertNull(remoteTracks(HttpClient(MockEngine { respond(file, HttpStatusCode.OK) }), "https://media.test/a", emptyMap()))
        assertNull(remoteTracks(HttpClient(MockEngine { respond("", HttpStatusCode.Forbidden) }), "https://media.test/a", emptyMap()))
        assertNull(remoteTracks(HttpClient(MockEngine { error("reset") }), "https://media.test/a", emptyMap()))
    }

    @Test fun aFileThatNeverListsItsTracksIsGivenUp() = realTime {
        val requests = RecordedList<String?>()
        val endless = MatroskaFile.EBML + MatroskaFile.segment(MatroskaFile.element("EC", ByteArray(300_000)))
        val client = HttpClient(MockEngine { request ->
            requests += request.headers[HttpHeaders.Range]
            respond(endless.copyOf(65_536).also { bytes -> if (requests.size > 1) endless.copyInto(bytes, 0, 21, 21 + 60_000) }, HttpStatusCode.PartialContent)
        })
        assertNull(remoteTracks(client, "https://media.test/a", emptyMap()))
        assertEquals(12, requests.size)
    }

    private fun realTime(test: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default, test) }
}
