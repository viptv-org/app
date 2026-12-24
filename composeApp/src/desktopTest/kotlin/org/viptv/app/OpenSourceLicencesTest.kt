package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.viptv.app.features.settings.LICENCE_UNREADABLE
import org.viptv.app.features.settings.LicenceBuild
import org.viptv.app.features.settings.LicenceNotice
import org.viptv.app.features.settings.LicenceNotices
import org.viptv.app.features.settings.LicenceWork
import org.viptv.app.features.settings.SettingsScreen
import org.viptv.app.features.settings.TvAboutSettings
import org.viptv.app.features.settings.TvLicenceListTag
import org.viptv.app.features.settings.TvLicencePanel
import org.viptv.app.features.settings.TvLicenceTextTag
import org.viptv.app.features.settings.licenceWorks
import org.viptv.app.resources.Res
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.app.updates.AppUpdater
import org.viptv.app.updates.LocalAppUpdater
import org.viptv.app.updates.UpdateFeeds
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private val licenceCaptureDir = System.getenv("VIPTV_LICENCE_CAPTURE_DIR")?.let(::File)

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class OpenSourceLicencesTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val updater = AppUpdater(FakeUpdatePlatform(feedJson(1301)), scope) { UpdateFeeds("https://viptv.example/updates/android/update.json") }

    @After fun close() = scope.cancel()

    private class Scene(width: Int, height: Int, content: @Composable () -> Unit) : AutoCloseable {
        val scene = ImageComposeScene(width, height, Density(1f), content = content)
        private var frame = 0L
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        fun render() = repeat(16) { scene.render(frame++ * FRAME_NANOS).close() }
        suspend fun settle(count: Int = 16) = repeat(count) { scene.render(frame++ * FRAME_NANOS).close(); delay(4) }
        fun renderOnce() = scene.render(frame++ * FRAME_NANOS).close()
        fun shows(value: String) = nodes().any { value in text(it) }
        fun showsSoon(value: String) = runCatching { frame = scene.renderUntil(from = frame, what = value) { shows(value) } }.isSuccess
        fun focused(): SemanticsNode? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
        fun clickable(value: String) = nodes().firstOrNull { it.config.contains(SemanticsActions.OnClick) && value in text(it) }
        suspend fun click(value: String) {
            frame = scene.clickWhenReady(what = "a clickable '$value'", from = frame) { clickable(value) }
            repeat(16) { scene.render(frame++ * FRAME_NANOS).close(); delay(4) }
        }
        fun capture(name: String) {
            val dir = licenceCaptureDir ?: return
            dir.mkdirs()
            scene.render(frame++ * FRAME_NANOS).use { image -> image.encodeToData()!!.use { File(dir, "$name.png").writeBytes(it.bytes) } }
        }
        override fun close() = scene.close()
    }

    private fun desktopPins(): Map<String, String> = File("../tools/linux-mpv/pins.env").readLines()
        .filter { "=" in it && !it.startsWith("#") }
        .associate { line -> line.substringBefore("=") to line.substringAfter("=") }


    private fun report(platform: String): JsonObject =
        Json.parseToJsonElement(File("build/licences/$platform/report.json").readText()).jsonObject

    private fun reportRows(platform: String): List<LicenceWork> = report(platform).getValue("rows").jsonArray.map { element ->
        val row = element.jsonObject
        LicenceWork(row.getValue("name").jsonPrimitive.content, row.getValue("licence").jsonPrimitive.content,
            row.getValue("sources").jsonArray.map { it.jsonPrimitive.content },
            row.getValue("texts").jsonArray.map { it.jsonPrimitive.content })
    }

    private suspend fun textOf(work: LicenceWork, platform: String): String {
        val parts = ArrayList<String>(work.texts.size)
        for (path in work.texts) {
            parts += if (path.startsWith("licenses/generated/")) {
                File("build/licences/$platform/resources/files/$path").readText()
            } else {
                Res.readBytes("files/$path").decodeToString()
            }
        }
        return parts.joinToString("\n\n")
    }

    @Test fun eachPlatformListsItsGeneratedRowsAndEveryTextCanBeRead() = runBlocking {
        val common = listOf("VIPTV application", "Onest and Bricolage Grotesque", "Live sport photography")
        val androidWorks = licenceWorks(LicenceBuild.Android).drop(common.size).map { it.name }
        assertEquals(androidWorks.sortedBy { it.lowercase() }, androidWorks, "the Android native rows are alphabetical")
        assertEquals(common, licenceWorks(LicenceBuild.Android).take(common.size).map { it.name })
        assertEquals(common, licenceWorks(LicenceBuild.Ios).map { it.name })
        assertEquals(common, licenceWorks(LicenceBuild.Web).map { it.name })

        val desktop = licenceWorks(LicenceBuild.Desktop)
        assertEquals(common, desktop.take(common.size).map { it.name }, "every build starts with the application, fonts and photography")
        assertEquals(desktop.drop(common.size).map { it.name }.sortedBy { it.lowercase() },
            desktop.drop(common.size).map { it.name }, "the desktop rows are alphabetical")
        val generatedDesktop = reportRows("desktop")
        assertEquals(generatedDesktop.map { it.name }, desktop.drop(common.size).map { it.name }, "the compiled rows equal the generated rows")
        assertTrue(generatedDesktop.any { it.name.startsWith("mpv ") }, "the packaged Linux runtime keeps its mpv row")
        assertTrue(generatedDesktop.any { it.name.startsWith("FFmpeg ") }, "the packaged Linux runtime keeps its FFmpeg row")

        val available = listOf("android", "desktop", "ios", "web").filter { File("build/licences/$it/report.json").isFile }
        assertTrue("desktop" in available, "the desktop licence report is generated before the test")
        for (platform in available) {
            val rows = reportRows(platform)
            val resolved = report(platform).getValue("resolved").jsonArray.map { item ->
                val value = item.jsonObject
                "${value.getValue("name").jsonPrimitive.content} ${value.getValue("version").jsonPrimitive.content}"
            }
            assertEquals(resolved.sortedBy { it.lowercase() }, rows.map { it.name }.sortedBy { it.lowercase() }, "$platform rows equal its resolved dependencies")
            assertTrue(rows.none { row -> listOf("junit", "robolectric", "kotlin-test", "coroutines-test").any { it in row.name.lowercase() } },
                "$platform has no test-only dependency")
            rows.forEach { work ->
                assertTrue(work.row.startsWith(work.name) && work.row.endsWith(" — ${work.licence}"), work.row)
                assertTrue(work.sources.isNotEmpty() && work.sources.all { it.startsWith("https://") }, work.name)
                assertTrue(work.texts.isNotEmpty(), work.name)
            }
            for (work in rows) {
                val text = textOf(work, platform)
                assertTrue(text.trim().length > 100, "$platform ${work.name}: the packaged text is readable")
            }
        }
        if ("android" in available) {
            assertTrue(reportRows("android").any { it.name.startsWith("androidx.media3:media3-exoplayer ") })
            assertTrue(reportRows("android").any { it.name.startsWith("github.com/anacrolix/torrent ") })
        }
        assertTrue(reportRows("desktop").any { it.name.startsWith("github.com/anacrolix/torrent ") })
        assertTrue(reportRows("desktop").any { it.name.startsWith("org.jetbrains.kotlinx:kotlinx-coroutines-core ") })
        if ("web" in available) {
            assertTrue(reportRows("web").any { it.name.startsWith("hls.js ") })
            assertTrue(reportRows("web").any { it.name.startsWith("@js-joda/core ") })
            assertTrue(reportRows("web").none { it.name.startsWith("ws ") }, "the web bundle carries no unused npm package")
        }
        for (work in desktop) {
            val notice = Res.readBytes("files/${work.texts.first()}").decodeToString()
            assertTrue(notice.isNotBlank(), work.name)
        }

        assertTextMatches(licenceWorks(LicenceBuild.Android), "FFmpeg audio decoders with the Media3 extension", listOf(
            "licenses/media3-ffmpeg/FFMPEG-LGPL-2.1" to File("../native/media3-ffmpeg/COPYING.FFmpeg.LGPLv2.1"),
            "licenses/media3-ffmpeg/MEDIA3-LICENSE" to File("../native/media3-ffmpeg/LICENSE"),
            "licenses/media3-ffmpeg/NOTICE.txt" to File("../native/media3-ffmpeg/src/main/assets/licenses/ffmpeg/NOTICE.txt"),
        ))
        assertTextMatches(desktop, "mpv", listOf(
            "licenses/mpv/LICENSE.GPL" to File("../native/mpv/LICENSE.GPL"),
            "licenses/mpv/LICENSE.LGPL" to File("../native/mpv/LICENSE.LGPL"),
            "licenses/mpv/NOTICE.txt" to File("../native/mpv/NOTICE.txt"),
        ))
    }

    private suspend fun assertTextMatches(works: List<LicenceWork>, name: String, pairs: List<Pair<String, File>>) {
        val work = works.first { it.name == name || it.name.startsWith("$name ") }
        assertEquals(pairs.map { it.first }, work.texts, "$name texts")
        for ((path, file) in pairs) {
            assertTrue(file.isFile, "${file.path} is missing")
            assertEquals(file.readBytes().decodeToString(), Res.readBytes("files/$path").decodeToString(), "$path differs from ${file.path}")
        }
    }

    @Test fun anUnreadableNoticeReportsTheFailure() = runBlocking {
        val broken = LicenceWork("Broken", "MIT License", listOf("https://example.invalid"), listOf("licenses/missing.txt"))
        val notices = LicenceNotices()
        notices.load(listOf(broken))
        assertEquals(LicenceNotice.Unreadable, notices.of(broken))
    }

    @Test fun noticeTextsAreReadOnlyWhenARowOpens() = runBlocking {
        val works = reportRows("desktop").filter { it.name.startsWith("mpv ") || it.name.startsWith("org.jetbrains.kotlinx:kotlinx-serialization-json ") }
        val notices = LicenceNotices()
        assertEquals(LicenceNotice.Loading, notices.of(works.first()))
        assertEquals(LicenceNotice.Loading, notices.of(works.last()))
        notices.load(works.first())
        assertTrue(notices.of(works.first()) is LicenceNotice.Loaded)
        assertEquals(LicenceNotice.Loading, notices.of(works.last()), "opening one row leaves the others unread")
    }

    @Test fun phoneListIsLazyAndOpensAText() = runBlocking {
        val works = licenceWorks(LicenceBuild.Desktop)
        Scene(390, 844) {
            ViptvTheme { Box(Modifier.fillMaxSize().background(Palette.background)) {
                CompositionLocalProvider(LocalAppUpdater provides updater) {
                    SettingsScreen(local = false, addons = emptyList(), enabledAddonIds = emptySet(), busy = false, error = null,
                        sessionNotice = null, install = {}, toggle = { _, _ -> }, remove = {}, profiles = {}, leave = {},
                        initialSection = "About", serverAddress = "https://viptv.example/")
                }
            } }
        }.use { scene ->
            scene.render()
            assertTrue(scene.shows("Open-source licences"))
            scene.capture("phone-390-about")
            scene.click("Open-source licences")
            assertTrue(scene.showsSoon(works.first().row), "the list opens")
            scene.settle(24)
            works.take(3).forEach { work -> assertTrue(scene.shows(work.row), work.row) }
            assertFalse(scene.shows(works.last().row), "the list is lazy, not every row is composed")
            val list = scene.nodes().first { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }
            assertTrue(list.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)!!.maxValue() > 0f, "the list scrolls")
            scene.capture("phone-390-list")
            scene.click(works.first().row)
            assertTrue(scene.showsSoon("GNU GENERAL PUBLIC LICENSE"), "the dialog shows the text")
            assertTrue(scene.shows(works.first().name) && scene.shows("Close"))
            scene.capture("phone-390-text")
            scene.click("Close")
            assertTrue(scene.shows(works.first().row), "Close returns to the list")
            assertFalse(scene.shows("Version 2, June 1991"), "Close dismisses the text")
        }
    }

    @Test fun desktopListIsLazyAndOpensAText() = runBlocking {
        val works = licenceWorks(LicenceBuild.Desktop)
        listOf("desktop-1280" to 1280, "desktop-1440" to 1440).forEach { (name, width) ->
            Scene(width, 900) {
                ViptvTheme(pointer = true) { Box(Modifier.fillMaxSize().background(Palette.background)) {
                    CompositionLocalProvider(LocalAppUpdater provides updater) {
                        SettingsScreen(local = false, addons = emptyList(), enabledAddonIds = emptySet(), busy = false, error = null,
                            sessionNotice = null, install = {}, toggle = { _, _ -> }, remove = {}, profiles = {}, leave = {},
                            initialSection = "About", desktop = true, serverAddress = "https://viptv.example/")
                    }
                } }
            }.use { scene ->
                scene.render()
                scene.capture("$name-about")
                scene.click("Open-source licences")
                assertTrue(scene.showsSoon(works.first().row), "$name: the list opens")
                scene.settle(24)
                works.take(4).forEach { work -> assertTrue(scene.shows(work.row), "$name ${work.row}") }
                assertFalse(scene.shows(works.last().row), "$name: the list is lazy")
                scene.capture("$name-list")
                scene.click(works.first().row)
                assertTrue(scene.showsSoon("GNU GENERAL PUBLIC LICENSE"), "$name: the dialog shows the text")
                scene.capture("$name-notice")
                scene.click("Close")
                assertFalse(scene.shows("Version 2, June 1991"), "$name: Close dismisses the text")
            }
        }
    }

    @Test fun tvListOpensTheTextAndBackRestoresTheRow() = runBlocking {
        val works = licenceWorks(LicenceBuild.Desktop)
        Scene(1920, 1080) {
            ViptvTheme(television = true) { Box(Modifier.fillMaxSize().background(Palette.background)) {
                CompositionLocalProvider(LocalAppUpdater provides updater) {
                    TvAboutSettings(local = false, address = "https://viptv.example/", profileName = "Alex", addonCount = 3,
                        enabledCount = 2, error = null, notice = null, scale = 1f, initial = FocusRequester(), sidebar = FocusRequester())
                }
            } }
        }.use { scene ->
            scene.render()
            scene.capture("tv-1920-about")
            scene.click("Open-source licences")
            assertTrue(scene.showsSoon(works.first().row), "the licence list opens")
            scene.settle(24)
            works.take(3).forEach { work -> assertTrue(scene.shows(work.row), work.row) }
            assertTrue(scene.text(scene.focused()!!).contains(works.first().row), "first row is focused")
            scene.capture("tv-1920-list-top")

            scene.scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown))
            scene.scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyUp))
            scene.renderOnce()
            assertTrue(scene.shows("GNU GENERAL PUBLIC LICENSE"), "OK opens the text in the panel")
            scene.capture("tv-1920-text-top")
            var waited = 0
            while (scene.nodes().none { it.config.getOrNull(SemanticsProperties.Focused) == true } && waited++ < 20) scene.renderOnce()

            val scrollNode = scene.nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == TvLicenceTextTag }
            val range = assertNotNull(scrollNode.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange), "the text scrolls")
            assertEquals(0f, range.value(), "the text starts at the top")
            scene.scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown))
            scene.renderOnce()
            val afterOne = scene.nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == TvLicenceTextTag }
                .config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)!!
            assertTrue(afterOne.value() > 0f, "Down scrolls the text in the same frame")

            scene.scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))
            scene.scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyUp))
            scene.settle(8)
            assertTrue(scene.shows(works.first().row) && scene.shows("Close"), "Back returns to the list")
            assertTrue(scene.text(scene.focused()!!).contains(works.first().row), "focus returns to the row that opened the text")

            scene.scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))
            scene.scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyUp))
            scene.settle(12)
            assertFalse(scene.shows(works.first().row), "Back closes the panel")
            assertTrue(scene.shows("Open-source licences"), "the About page is back")
            assertTrue(scene.text(scene.focused()!!).contains("Open-source licences"), "focus returns to the Open-source licences row")
        }
    }

    @Test fun tvListReachesItsLastRowFullyAboveTheBottomEdge() = runBlocking {
        val works = licenceWorks(LicenceBuild.Desktop)
        Scene(1920, 1080) {
            ViptvTheme(television = true) { Box(Modifier.fillMaxSize().background(Palette.background)) {
                CompositionLocalProvider(LocalAppUpdater provides updater) {
                    TvAboutSettings(local = false, address = "https://viptv.example/", profileName = "Alex", addonCount = 3,
                        enabledCount = 2, error = null, notice = null, scale = 1f, initial = FocusRequester(), sidebar = FocusRequester())
                }
            } }
        }.use { scene ->
            scene.render()
            scene.click("Open-source licences")
            assertTrue(scene.showsSoon(works.first().row), "the licence list opens")
            scene.settle(12)
            repeat(works.size / 2) {
                scene.scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown))
                scene.scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyUp))
                scene.renderOnce()
            }
            scene.settle(8)
            val middle = scene.text(assertNotNull(scene.focused(), "a row has focus"))
            assertTrue(middle.isNotBlank() && !middle.contains(works.first().row), "held Down reaches the middle: '$middle'")
            scene.capture("tv-1920-list-middle")
            repeat(works.size - 1 - works.size / 2) {
                scene.scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown))
                scene.scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyUp))
                scene.renderOnce()
            }
            scene.settle(12)
            val last = works.last()
            val focused = assertNotNull(scene.focused(), "a row has focus")
            assertTrue(scene.text(focused).contains(last.row), "Down reaches the last row, focused '${scene.text(focused)}'")
            val list = scene.nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == TvLicenceListTag }
            scene.capture("tv-1920-list-end")
            assertTrue(focused.boundsInRoot.top >= list.boundsInRoot.top - 1f, "the last row is fully inside the list: row ${focused.boundsInRoot} list ${list.boundsInRoot}")
            assertTrue(focused.boundsInRoot.bottom <= list.boundsInRoot.bottom + 1f, "the last row is fully above the list's bottom edge: row ${focused.boundsInRoot} list ${list.boundsInRoot}")
        }
    }

    @Test fun tvPanelKeepsTheUnreadableTextInPlace() = runBlocking {
        val missing = LicenceWork("Missing", "MIT License", listOf("https://example.invalid"), listOf("licenses/missing.txt"))
        val notices = LicenceNotices().apply { load(listOf(missing)) }
        Scene(1920, 1080) {
            ViptvTheme(television = true) { Box(Modifier.fillMaxSize().background(Palette.background)) {
                TvLicencePanel(listOf(missing), notices, 1f, dismiss = {})
            } }
        }.use { scene ->
            scene.render()
            assertTrue(scene.shows(missing.row))
            scene.scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown))
            scene.scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyUp))
            scene.renderOnce()
            assertTrue(scene.shows(LICENCE_UNREADABLE), "the failure text takes the text's place")
        }
    }
}
