package org.viptv.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun startup() {
        val device = Journeys.device()
        rule.collect(
            packageName = Journeys.TARGET,
            maxIterations = 10,
            stableIterations = 3,
            includeInStartupProfile = true,
        ) {
            startActivityAndWait(Journeys.previewIntent("Home"))
            device.waitForHome(20_000)
        }
    }

    @Test
    fun journeys() {
        val device = Journeys.device()
        val tv = Journeys.television()
        rule.collect(
            packageName = Journeys.TARGET,
            maxIterations = 8,
            stableIterations = 3,
        ) {
            startActivityAndWait(Journeys.previewIntent("Home", "Native"))
            if (tv) tvHomeToPlayer(device) else phoneHomeToPlayer(device)

            startActivityAndWait(Journeys.previewIntent("Search"))
            searchTyping(device)

            startActivityAndWait(Journeys.previewIntent("Live"))
            if (tv) liveGuideScroll(device) else phoneLiveScroll(device)
        }
    }
}
