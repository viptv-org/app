package org.viptv.app

import org.viptv.app.features.player.providerSubtitleGroups
import org.viptv.app.player.PlaybackTrack
import kotlin.test.*

class SubtitleTrackGroupsTest {
    @Test fun sameLanguageKeepsEveryReleaseEvenWhenTheProviderOmitsReleaseLabels() {
        val groups = providerSubtitleGroups(listOf(
            PlaybackTrack(-1, "eng · OpenSubtitles v3", false, "eng"),
            PlaybackTrack(-2, "eng · OpenSubtitles v3", true, "en"),
            PlaybackTrack(-3, "Festival edition · Other provider", false, "en", hearingImpaired = true),
            PlaybackTrack(1, "English (SDH)", false, "en"),
        ))
        val english = groups.single()
        assertEquals("English", english.language)
        assertTrue(english.selected)
        assertEquals(listOf(-1, -2, -3), english.releases.map { it.track.id })
        assertEquals(listOf("Release 1", "Release 2", "Festival edition"), english.releases.map { it.title })
        assertEquals("English · Other provider · SDH", english.releases.last().detail)
    }

    @Test fun providerLanguageUsesItsFullName() {
        val groups = providerSubtitleGroups(listOf(PlaybackTrack(-1, "vie · OpenSubtitles v3", false, "vie")))
        assertEquals("Vietnamese", groups.single().language)
    }
}
