package org.viptv.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class EpisodeCaptionScanTest {
    private val handWritten = Regex("""S\$(\{[^}]*}|\w+)( ·)? E\$""")

    @Test fun oneCaptionNamesASeasonAndEpisode() {
        val writers = File("src").listFiles().orEmpty().filter { it.name.endsWith("Main") }
            .flatMap { source -> source.walkTopDown().filter { it.extension == "kt" && handWritten.containsMatchIn(it.readText()) } }
            .map { it.name }.sorted()
        assertEquals(listOf("MediaPresentation.kt", "RemoteCalendar.kt"), writers,
            "name an episode with EpisodeCoordinates.caption(): it leaves out a season the provider doesn't give")
    }
}
