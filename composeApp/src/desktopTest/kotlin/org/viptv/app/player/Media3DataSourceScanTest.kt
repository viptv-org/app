package org.viptv.app.player

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Media3DataSourceScanTest {
    private val root = File("src/androidMain")
    private val appRoot = File("../androidApp/src/main")
    private val builders = Regex("""\b(DefaultHttpDataSource|DefaultDataSource|OkHttpDataSource|CronetDataSource)\.Factory\(""")

    @Test fun everyMedia3HttpSourceIsBuiltByTheSharedFactory() {
        val roots = listOf(root, appRoot)
        roots.forEach { assertTrue(it.isDirectory, "Missing source root ${it.absolutePath}") }
        val sources = roots.flatMap { root -> root.walkTopDown().filter { it.extension == "kt" }.toList() }
        val offenders = sources.filter { it.name != "Media3DataSources.kt" && builders.containsMatchIn(it.readText()) } +
            sources.filter { val text = it.readText(); "ExoPlayer.Builder(" in text && ".setMediaSourceFactory(" !in text }
        assertEquals(emptyList(), offenders.map { it.path }, "Build Media3 data sources with media3DataSourceFactory so they follow cross-protocol redirects")
    }
}
