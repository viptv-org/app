package org.viptv.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun coldStartHome() = measure(CompilationMode.Partial(BaselineProfileMode.Require))

    @Test
    fun coldStartHomeWithoutProfile() = measure(CompilationMode.None())

    private fun measure(compilation: CompilationMode) = rule.measureRepeated(
        packageName = Journeys.TARGET,
        compilationMode = compilation,
        metrics = listOf(StartupTimingMetric()),
        startupMode = StartupMode.COLD,
        iterations = 5,
        setupBlock = {
            pressHome()
            killProcess()
        },
    ) {
        val device = Journeys.device()
        startActivityAndWait(Journeys.previewIntent("Home"))
        device.waitForHome(20_000)
    }
}
