package org.viptv.app.downloads

import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RankedSources
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadLanguageTest {
    private val english = ProfilePreferences(preferred_audio_language = "en", preferred_subtitle_language = "en", subtitle_mode = "foreign")
    private val japanese = audio("jpn")
    private val chinese = subtitle("chi", "简体中文")

    @Test fun japaneseWithOnlyChineseSubtitlesFails() {
        assertEquals("en", missing(japanese, chinese))
        assertEquals("en", missing(japanese, chinese, subtitle("eng", "Signs & Songs")))
        assertEquals("en", missing(japanese, chinese, subtitle("eng", forced = true)))
        assertEquals("en", missing(japanese))
    }

    @Test fun wantedSpeechOrDialogueFromTheFileOrAnAddOnPasses() {
        assertNull(missing(japanese, audio("eng"), chinese))
        assertNull(missing(japanese, chinese, subtitle("en-US", "Full Dialogue")))
        assertNull(missing(japanese, chinese, DownloadTrack("subtitle", "en", "English", embedded = false)))
        assertEquals("en", missing(japanese, chinese, DownloadTrack("subtitle", "en", "Signs", embedded = false)))
    }

    @Test fun anythingUnlabelledPasses() {
        assertNull(missing(audio(null), chinese))
        assertNull(missing(japanese, chinese, subtitle(null)))
        assertNull(missing(japanese, chinese, subtitle("und")))
        assertNull(missing(chinese))
        assertNull(missing())
        assertNull(missing(japanese, listed = false))
        assertEquals("en", missing(japanese, chinese, listed = false))
        assertNull(missing(japanese, named = listOf("en")))
        assertEquals("en", missing(japanese, chinese, named = listOf("en")))
    }

    @Test fun theProfileDecidesWhatIsWanted() {
        assertNull(missing(japanese, chinese, preferences = english.copy(subtitle_mode = "never")))
        assertNull(missing(japanese, chinese, preferences = english.copy(preferred_subtitle_language = "zh")))
        assertNull(missing(japanese, chinese, preferences = english.copy(preferred_audio_language = "ja")))
        assertEquals("en", missing(japanese, chinese, preferences = english.copy(preferred_audio_language = "ja", subtitle_mode = "always")))
        assertEquals("fr", missing(japanese, chinese, preferences = english.copy(preferred_audio_language = "fr", preferred_subtitle_language = null)))
        assertEquals("en", missing(japanese, chinese, preferences = ProfilePreferences()))
    }

    @Test fun aReleaseNameFailsOnlyWhenItListsOtherLanguages() {
        val languages = DownloadLanguages(english)
        fun named(audio: List<String> = emptyList(), subtitles: List<String> = emptyList(), flags: List<String> = emptyList()) =
            languages.names(SourceCandidate("s", "addon", "s", audio_languages = audio, subtitle_languages = subtitles, audio_flags = flags))
        assertFalse(named(subtitles = listOf("zh", "ja")))
        assertFalse(named(audio = listOf("ja"), subtitles = listOf("fr")))
        assertTrue(named())
        assertTrue(named(subtitles = listOf("zh", "en")))
        assertTrue(named(audio = listOf("ja", "en"), subtitles = listOf("zh")))
        assertTrue(named(subtitles = listOf("zh"), flags = listOf("dual")))
        assertTrue(named(subtitles = listOf("zh"), flags = listOf("dubbed")))
        assertFalse(named(audio = listOf("ja"), subtitles = listOf("zh"), flags = listOf("dubbed")))
    }

    @Test fun aSmallerReleaseWithOnlyChineseSubtitlesNeverComesFirst() {
        val rows = listOf(row("plain", 9), row("chinese", 1, subtitles = listOf("zh")), row("other", 5))
        assertEquals(listOf("other", "plain", "chinese"), downloadCandidates(RankedSources(rows), 1080, DownloadLanguages(english)).map { it.id })
    }

    @Test fun aReplacementFitsTheRemainingDataAndNamesNoOtherLanguage() {
        val record = DownloadRecord("d", "p", card(), addedAtMillis = 0, replaces = "o", replacementBytes = MAX_REPLACEMENT_BYTES - 10)
        val rows = listOf(row("big", 11), row("chinese", 1, subtitles = listOf("zh")), row("fits", 10), row("unknown", null))
        assertEquals(listOf("fits", "unknown"), replacementCandidates(rows, record, DownloadLanguages(english)).map { it.id })
    }

    @Test fun aGroupThatFailedOnAnotherEpisodeComesLast() {
        val rows = listOf(row("bad", 1, group = "x"), row("good", 1, group = "y"), row("none", 1))
        assertEquals(listOf("good", "none", "bad"), downloadOrder(rows, null, null, avoided = listOf(row("earlier", 1, group = "x"))).map { it.id })
        assertEquals(listOf("bad", "good", "none"), downloadOrder(rows, null, row("chosen", 1, group = "x"), avoided = listOf(row("earlier", 1, group = "x"))).map { it.id })
    }

    private fun audio(language: String?) = DownloadTrack("audio", language, null, embedded = true)
    private fun subtitle(language: String?, label: String? = null, forced: Boolean = false) = DownloadTrack("subtitle", language, label, embedded = true, forced = forced)
    private fun missing(vararg tracks: DownloadTrack, listed: Boolean = true, named: List<String> = emptyList(), preferences: ProfilePreferences = english) =
        DownloadLanguages(preferences).missing(tracks.toList(), listed, named)
    private fun row(id: String, size: Long?, subtitles: List<String> = emptyList(), group: String? = null) = SourceCandidate(id, "addon", id, quality_height = 1080,
        delivery = "http", subtitle_languages = subtitles, binge_group = group, presentation = SourcePresentation(size_bytes = size))
    private fun card() = org.viptv.engine.wire.Card(org.viptv.engine.wire.MediaIdentity("tt1", "movie", emptyList()), provider_id = "c", title = "t", badges = emptyList())
}
