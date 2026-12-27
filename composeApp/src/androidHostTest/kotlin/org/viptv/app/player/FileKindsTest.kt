package org.viptv.app.player

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@UnstableApi
class FileKindsTest : SeekingTest() {
    @get:Rule val folder = TemporaryFolder()

    private val files = mapOf(
        "indexed.mkv" to film(Index.Listed, filled = true),
        "indexed-without-length.mkv" to film(Index.Listed, filled = true, headerMillis = null),
        "index-first.mp4" to Mp4File.of(SECONDS, indexFirst = true),
        "index-last.mp4" to Mp4File.of(SECONDS, indexFirst = false),
        "fragments-index-first.mp4" to FragmentedMp4File.of(SECONDS, FragmentedMp4File.Index.First),
        "fragments-index-last.mp4" to FragmentedMp4File.of(SECONDS, FragmentedMp4File.Index.Last),
        "film.ts" to TransportStreamFile.of(0 until SECONDS),
    )
    private val segments = (0 until SECONDS step SEGMENT).map { it until it + SEGMENT }
    private val playlists = mapOf("ts/film.m3u8" to playlist("ts"), "mp4/film.m3u8" to playlist("m4s", opening = "opening.mp4"))
    private val parts = segments.flatMapIndexed { index, seconds ->
        listOf("ts/$index.ts" to TransportStreamFile.of(seconds), "mp4/$index.m4s" to FragmentedMp4File.fragments(seconds))
    }.toMap() + ("mp4/opening.mp4" to FragmentedMp4File.opening)

    @Test fun everyDownloadStartsAtItsPlaceSkipsAndEnds() = each(files.mapValues { (name, content) -> saved(name, content) }) { playsThrough() }

    @Test fun everyStreamStartsAtItsPlaceSkipsAndEnds() = LocalServer(files + playlists + parts).use { server ->
        each((files + playlists).mapValues { (name, _) -> server.address(name) }) { playsThrough() }
    }

    @Test fun fragmentsWithoutAnIndexSayTheyCannotSeekAndKeepThePlace() {
        val content = FragmentedMp4File.of(SECONDS, FragmentedMp4File.Index.None)
        LocalServer(mapOf("fragments.mp4" to content)).use { server ->
            each(mapOf("download" to saved("fragments.mp4", content), "stream" to server.address("fragments.mp4"))) {
                assertEquals(0, player.currentPosition)
                input.place.sought(90_000, chosen = true)
                asks(PlayerCommand.Seek(90_000))
                assertEquals(0, player.currentPosition)
                assertTrue(PlayerFact.ControlFailed(PlaybackControl.Seek) in facts.snapshot())
                assertEquals(60_000, input.place.toReopen(PlayerFact.Progress(500, null)))
                assertTrue(lines.snapshot().any { it.startsWith("container=") && "seekable=false" in it }, "${lines.snapshot()}")
                endsWhereTheFilmDoes()
            }
        }
    }

    private fun Playing.playsThrough() {
        assertEquals(60_000, player.currentPosition)
        skips(10_000, to = 70_000)
        skips(10_000, to = 80_000)
        skips(-10_000, to = 70_000)
        seeks(100_000)
        seeks(20_000)
        seeks(115_000)
        endsWhereTheFilmDoes()
        assertEquals(listOf(60_000L), startedAt())
    }

    private fun Playing.skips(byMillis: Long, to: Long) {
        scope.launch { session.skip(byMillis) }
        lands(to)
    }

    private fun Playing.endsWhereTheFilmDoes() {
        player.play()
        idleUntil(stepMillis = 250) { session.progress(); PlayerFact.Status("Ended") in facts.snapshot() || PlayerFact.Failed in facts.snapshot() }
        val last = facts.snapshot().filterIsInstance<PlayerFact.Progress>().last()
        assertTrue(last.positionMillis in FILM_END && last.durationMillis.let { it == null || it in FILM_END }, "$last")
        assertTrue(PlayerFact.Failed !in facts.snapshot())
    }

    private fun each(kinds: Map<String, String>, check: Playing.() -> Unit) {
        val wrong = kinds.mapNotNull { (name, address) ->
            facts.clear()
            lines.clear()
            runCatching { plays(address, startMillis = 60_000, check) }.exceptionOrNull()?.let { "$name: ${it.message}" }
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n", prefix = "\n"))
    }

    private fun saved(name: String, content: ByteArray) = Uri.fromFile(folder.newFile(name).apply { writeBytes(content) }).toString()

    private fun playlist(suffix: String, opening: String? = null) = buildString {
        appendLine("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:$SEGMENT\n#EXT-X-PLAYLIST-TYPE:VOD")
        if (opening != null) appendLine("#EXT-X-MAP:URI=\"$opening\"")
        segments.indices.forEach { appendLine("#EXTINF:$SEGMENT.0,\n$it.$suffix") }
        appendLine("#EXT-X-ENDLIST")
    }.encodeToByteArray()
}

private const val SECONDS = 120
private const val SEGMENT = 6
private val FILM_END = 118_000L..121_000L
