package org.viptv.app

import org.viptv.app.player.ExpectedTitle
import org.viptv.app.player.standInClip
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StandInClipTest {
    private val minute = 60_000L
    private val statusClips = listOf(8_000L, 20_000L, 30_000L)
    private val longStatusClip = 120_000L
    private val savedAt = 467_000L

    private fun refused(duration: Long?, title: ExpectedTitle, why: String) = assertTrue(standInClip(duration, title), "$why at $duration ms")
    private fun plays(duration: Long?, title: ExpectedTitle, why: String) = assertFalse(standInClip(duration, title), "$why at $duration ms")

    @Test fun everyShortStatusClipIsRefusedOnAnyOneSignOfALongerTitle() {
        for (clip in statusClips) {
            refused(clip, ExpectedTitle(savedMillis = savedAt), "a saved position far past the end")
            refused(clip, ExpectedTitle(runtimeMillis = 24 * minute), "a listed runtime")
            refused(clip, ExpectedTitle(seasonMillis = 24 * minute), "the rest of the season")
            refused(clip, ExpectedTitle(notCached = true), "a source marked not cached")
            refused(clip, ExpectedTitle(declaredBytes = 1_400_000_000), "a file size no such clip could have")
        }
    }

    @Test fun aLongerStatusClipNeedsASavedPositionOrTheNotCachedMark() {
        refused(longStatusClip, ExpectedTitle(savedMillis = 500_000), "a saved position far past the end")
        refused(longStatusClip, ExpectedTitle(runtimeMillis = 24 * minute, notCached = true), "a source marked not cached")
        plays(longStatusClip, ExpectedTitle(runtimeMillis = 24 * minute), "a listed runtime alone")
        plays(longStatusClip, ExpectedTitle(seasonMillis = 24 * minute), "the rest of the season alone")
    }

    @Test fun aRealShortTitleAlwaysPlays() {
        plays(3 * minute, ExpectedTitle(savedMillis = 20 * minute, seasonMillis = 24 * minute, notCached = true, declaredBytes = 40_000_000_000),
            "a three-minute episode whatever else is said about it")
        plays(minute, ExpectedTitle(runtimeMillis = minute, seasonMillis = 24 * minute, notCached = true), "a one-minute short listed as one minute")
        plays(30_000, ExpectedTitle(runtimeMillis = minute, seasonMillis = 24 * minute, notCached = true), "a half-minute short listed as one minute")
        plays(minute, ExpectedTitle(seasonMillis = 24 * minute), "one short episode in a long season")
        plays(30_000, ExpectedTitle(seasonMillis = 24 * minute, special = true), "a short special")
        plays(90_000, ExpectedTitle(notCached = true, declaredBytes = 100_000_000), "an uncached short whose file size fits its length")
    }

    @Test fun nothingKnownAboutTheTitleOrTheLengthMeansPlay() {
        for (clip in statusClips + longStatusClip) plays(clip, ExpectedTitle(), "no evidence")
        val everything = ExpectedTitle(savedMillis = savedAt, runtimeMillis = 24 * minute, seasonMillis = 24 * minute, notCached = true)
        for (unknown in listOf(null, 0L, -1L)) plays(unknown, everything, "an unknown length")
        plays(30_000, ExpectedTitle(savedMillis = 0, runtimeMillis = 0, seasonMillis = 0, declaredBytes = 0), "empty facts")
    }

    @Test fun theLengthLimitsAreExact() {
        val saved = ExpectedTitle(savedMillis = 10 * minute)
        refused(150_000, saved, "the longest clip judged")
        plays(150_001, saved, "one millisecond past it")
        val listed = ExpectedTitle(runtimeMillis = 24 * minute)
        refused(35_000, listed, "the longest clip judged on the runtime alone")
        plays(35_001, listed, "one millisecond past it")
        refused(30_000, ExpectedTitle(runtimeMillis = 2 * minute), "a title four times as long")
        plays(30_001, ExpectedTitle(runtimeMillis = 2 * minute), "a title less than four times as long")
    }
}
