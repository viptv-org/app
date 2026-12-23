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
import java.io.File
import kotlinx.serialization.json.Json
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
    private val updater = AppUpdater(FakeUpdatePlatform(feedJson(1301)), scope) { "https://viptv.example/updates/android/update.json" }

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

    @Test fun eachBuildListsExactlyItsWorksAndEveryTextCanBeRead() = runBlocking {
        val common = listOf("VIPTV application", "Onest and Bricolage Grotesque", "Live sport photography")
        val android = listOf("Expat", "FFmpeg audio decoders with the Media3 extension", "Fontconfig", "FreeType", "FriBidi",
            "HarfBuzz", "libass", "libass-android", "libunibreak")
        val pins = desktopPins()
        val labels = mapOf("DAV1D" to "dav1d", "FFMPEG" to "FFmpeg", "HARFBUZZ" to "HarfBuzz", "LIBASS" to "libass",
            "LIBPLACEBO" to "libplacebo", "LIBUNIBREAK" to "libunibreak", "LIBXML2" to "libxml2", "MPV" to "mpv", "ZIMG" to "zimg")
        val built = Regex("""for name in ([A-Z0-9 ]+); do""")
            .find(File("../tools/linux-mpv/build.sh").readText())!!.groupValues[1].trim().split(" ")
        assertEquals(labels.keys.sorted(), built.sorted(), "every library the desktop runtime builds has a licence row")
        val manifest = File("build/processedResources/desktop/main/mpv-runtime").walkTopDown().first { it.name == "manifest.json" }
        val manifestJson = Json.parseToJsonElement(manifest.readText()).jsonObject
        val files = manifestJson.getValue("files").jsonObject.keys
        val manifestLine = Regex("""(?i)^\s*(mpv|ffmpeg|libass|harfbuzz|zimg|libplacebo|dav1d|libunibreak|libxml2)\b(?:\s+version:)?\s+v?(\S+)""")
        val versions = buildMap {
            for (line in manifestJson.getValue("source_versions").jsonArray.map { it.jsonPrimitive.content }) {
                val match = manifestLine.find(line) ?: continue
                putIfAbsent(match.groupValues[1].lowercase(), match.groupValues[2].trimEnd('.', ',', ')'))
            }
        }
        val desktop = built.map { project ->
            val label = labels.getValue(project)
            "${label} ${versions[label.lowercase()] ?: pins.getValue("${project}_VERSION")}"
        }.sortedBy { it.substringBefore(" ").lowercase() }
        val libraries = mapOf("mpv" to "libmpv", "FFmpeg" to "libavcodec", "dav1d" to "libdav1d", "HarfBuzz" to "libharfbuzz",
            "libass" to "libass", "libplacebo" to "libplacebo", "libunibreak" to "libunibreak", "libxml2" to "libxml2", "zimg" to "libzimg")
        for ((name, library) in libraries) {
            val renamed = "libviptv-" + library.removePrefix("lib")
            assertTrue(files.any { it.startsWith(library) || it.startsWith(renamed) }, "the desktop manifest names $library beside $name")
        }
        assertTrue(files.none { "libass-android" in it }, "the desktop manifest carries no Android subtitle library")
        val expected = mapOf(
            LicenceBuild.Android to common + android,
            LicenceBuild.Desktop to common + desktop,
            LicenceBuild.Ios to common,
            LicenceBuild.Web to common,
        )
        for ((build, names) in expected) {
            val works = licenceWorks(build)
            assertEquals(names, works.map { it.name }, "$build rows")
            assertEquals(common, works.take(common.size).map { it.name }, "$build starts with the application, fonts and photography")
            assertEquals(works.drop(common.size).map { it.name }.sortedBy { it.lowercase() },
                works.drop(common.size).map { it.name }, "$build native rows are alphabetical")
            works.forEach { work ->
                assertTrue(work.row.startsWith(work.name) && work.row.endsWith(" — ${work.licence}"), work.row)
                assertTrue(work.sources.isNotEmpty() && work.sources.all { it.startsWith("https://") }, work.name)
                assertTrue(work.texts.isNotEmpty(), work.name)
            }
        }
        assertTrue(licenceWorks(LicenceBuild.Desktop).none { it.name == "libass-android" }, "desktop bundles no Android subtitle library")
        assertTrue(licenceWorks(LicenceBuild.Web).none { it.name.startsWith("mpv") }, "web bundles no native library")

        for (build in LicenceBuild.entries) {
            val works = licenceWorks(build)
            val notices = LicenceNotices()
            notices.load(works)
            works.forEach { work ->
                val notice = notices.of(work)
                assertTrue(notice is LicenceNotice.Loaded, "$build ${work.name}: ${notice}")
                assertTrue((notice as LicenceNotice.Loaded).text.trim().length > 200, "${work.name} text")
            }
        }
        assertTextMatches(licenceWorks(LicenceBuild.Android), "FFmpeg audio decoders with the Media3 extension", listOf(
            "licenses/media3-ffmpeg/FFMPEG-LGPL-2.1" to File("../native/media3-ffmpeg/COPYING.FFmpeg.LGPLv2.1"),
            "licenses/media3-ffmpeg/MEDIA3-LICENSE" to File("../native/media3-ffmpeg/LICENSE"),
            "licenses/media3-ffmpeg/NOTICE.txt" to File("../native/media3-ffmpeg/src/main/assets/licenses/ffmpeg/NOTICE.txt"),
        ))
        assertTextMatches(licenceWorks(LicenceBuild.Desktop), "mpv", listOf(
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
            works.forEach { work ->
                assertTrue(scene.shows(work.row), work.row)
                work.sources.forEach { assertTrue(scene.shows(it), "${work.name} source $it") }
            }
            assertTrue(scene.text(scene.focused()!!).contains(works.first().row), "first row is focused")
            scene.capture("tv-1920-list")

            scene.scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown))
            scene.scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyUp))
            scene.renderOnce()
            assertTrue(scene.shows("GNU GENERAL PUBLIC LICENSE"), "OK opens the text in the panel")
            assertTrue(scene.shows("Version 2, June 1991"))
            scene.capture("tv-1920-text-top")
            var waited = 0
            while (scene.nodes().none { it.config.getOrNull(SemanticsProperties.Focused) == true } && waited++ < 20) scene.renderOnce()

            val scrollNode = scene.nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == TvLicenceTextTag }
            val range = assertNotNull(scrollNode.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange), "the text scrolls")
            assertEquals(0f, range.value(), "the text starts at the top")
            assertTrue(range.maxValue() > 0f, "the notice is longer than the panel")
            scene.scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown))
            scene.renderOnce()
            val afterOne = scene.nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == TvLicenceTextTag }
                .config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)!!
            assertTrue(afterOne.value() > 0f, "Down scrolls the text in the same frame")
            var presses = 1
            while (presses < 60) {
                val current = scene.nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == TvLicenceTextTag }
                    .config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)!!
                if (current.value() >= current.maxValue()) break
                scene.scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown))
                scene.renderOnce()
                presses++
            }
            val atEnd = scene.nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == TvLicenceTextTag }
            val endRange = atEnd.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)!!
            assertEquals(endRange.maxValue(), endRange.value(), "Down reaches the last line")
            val textNode = scene.nodes().first { scene.text(it).contains("GNU GENERAL PUBLIC LICENSE") }
            assertTrue(scene.text(textNode).contains("Public License instead of this License."), "the last line of the GPL is composed")
            assertTrue(textNode.boundsInRoot.bottom <= atEnd.boundsInRoot.bottom + 1f, "the last line sits above the panel edge")
            scene.capture("tv-1920-text-end")

            scene.scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))
            scene.scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyUp))
            scene.settle(8)
            assertTrue(scene.shows(works.first().row) && scene.shows("Close"), "Back returns to the list")
            assertTrue(scene.text(scene.focused()!!).contains(works.first().row), "focus returns to the row that opened the text")

            scene.scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))
            scene.scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyUp))
            scene.settle(12)
            assertFalse(scene.shows(works.first().row), "Back closes the panel")
            assertTrue(scene.shows("Version") && scene.shows("Open-source licences"), "the About page is back")
            assertTrue(scene.text(scene.focused()!!).contains("Open-source licences"), "focus returns to the Open-source licences row")
        }
    }

    @Test fun phoneListOpensEachTextAndClosesIt() = runBlocking {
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
            assertFalse(scene.shows("Application and font notices"))
            assertFalse(scene.shows("Third-party notices"))
            scene.capture("phone-390-about")
            scene.click("Open-source licences")
            assertTrue(scene.showsSoon(works.first().row), "the list opens")
            scene.settle(24)
            works.forEach { work ->
                assertTrue(scene.shows(work.row), work.row)
                work.sources.forEach { assertTrue(scene.shows(it), "${work.name} source $it") }
            }
            assertTrue(scene.shows("Open-source licences"))
            scene.capture("phone-390-list")
            val mpv = works.first { it.name.startsWith("mpv ") }
            scene.click(mpv.row)
            assertTrue(scene.showsSoon("GNU GENERAL PUBLIC LICENSE"), "the dialog shows the text")
            assertTrue(scene.shows(mpv.name))
            assertTrue(scene.shows("Close"))
            scene.capture("phone-390-text")
            scene.click("Close")
            assertTrue(scene.shows(works.first().row), "Close returns to the list")
            assertFalse(scene.shows("Version 2, June 1991"), "Close dismisses the text")
        }
    }

    @Test fun desktopListShowsItsWorksAndOpensAText() = runBlocking {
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
                assertTrue(scene.shows("Open-source licences"))
                assertFalse(scene.shows("Application and font notices"))
                scene.capture("$name-about")
                scene.click("Open-source licences")
                assertTrue(scene.showsSoon(works.first().row), "$name: the list opens")
                scene.settle(24)
                works.forEach { work ->
                    assertTrue(scene.shows(work.row), "$name ${work.row}")
                    work.sources.forEach { assertTrue(scene.shows(it), "$name ${work.name} source $it") }
                }
                scene.capture("$name-list")
                if (name == "desktop-1280") {
                    val dav1d = works.first { it.name.startsWith("dav1d ") }
                    scene.click(dav1d.row)
                    assertTrue(scene.showsSoon("Redistribution and use in source and binary forms"), "the dialog shows the text")
                    assertTrue(scene.shows(dav1d.name) && scene.shows("Close"))
                    scene.capture("desktop-1280-notice")
                    scene.click("Close")
                    assertFalse(scene.shows("All rights reserved."), "Close dismisses the text")
                }
            }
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
            repeat(works.size - 1) {
                scene.scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown))
                scene.scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyUp))
                scene.renderOnce()
            }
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
