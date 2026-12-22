package org.viptv.baselineprofile

import android.view.KeyEvent
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FrameBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun homeAndDetailsScroll() = measure(CompilationMode.Partial(BaselineProfileMode.Require))

    @Test
    fun homeAndDetailsScrollWithoutProfile() = measure(CompilationMode.None())

    private fun measure(compilation: CompilationMode) = rule.measureRepeated(
        packageName = Journeys.TARGET,
        compilationMode = compilation,
        metrics = listOf(FrameTimingMetric()),
        iterations = 3,
        setupBlock = {
            pressHome()
            killProcess()
        },
    ) {
        val device = Journeys.device()
        startActivityAndWait(Journeys.previewIntent("Home"))
        device.waitForHome(20_000)
        repeat(4) { device.pressKeyCode(KeyEvent.KEYCODE_DPAD_DOWN); Journeys.sleep(450) }
        repeat(8) { device.pressKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT); Journeys.sleep(180) }
        repeat(8) { device.pressKeyCode(KeyEvent.KEYCODE_DPAD_LEFT); Journeys.sleep(180) }
        repeat(3) { device.pressKeyCode(KeyEvent.KEYCODE_DPAD_UP); Journeys.sleep(450) }
        device.openCard(listOf("The Whisper Man", "Weapons", "The Invite"))
        device.clickLabel("Play", 20_000)
        device.waitForLabel("Choose a source", 20_000)
        repeat(4) { device.pressKeyCode(KeyEvent.KEYCODE_DPAD_DOWN); Journeys.sleep(300) }
        repeat(3) { device.pressKeyCode(KeyEvent.KEYCODE_DPAD_UP); Journeys.sleep(300) }
        device.pressKeyCode(KeyEvent.KEYCODE_BACK)
        Journeys.sleep(600)
    }
}
