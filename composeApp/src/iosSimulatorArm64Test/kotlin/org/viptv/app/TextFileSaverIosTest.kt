@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class, kotlin.native.runtime.NativeRuntimeApi::class)

package org.viptv.app

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlin.native.runtime.GC
import org.viptv.app.components.DocumentExportDelegate
import org.viptv.app.components.TextFileExport
import org.viptv.app.components.TextFileExporter
import org.viptv.app.components.TextFileSaver
import org.viptv.app.components.blocksPresentation
import org.viptv.app.components.platformTextFileSaver
import platform.Foundation.NSData
import platform.Foundation.NSDataWritingFileProtectionComplete
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.UIKit.*
import kotlin.test.*

class TextFileSaverIosTest {
    private fun temporaryDirectory(): String {
        val directory = NSTemporaryDirectory().trimEnd('/') + "/viptv-1678-" + NSUUID().UUIDString
        assertTrue(NSFileManager.defaultManager.createDirectoryAtPath(directory, true, null, null))
        return directory
    }

    private fun data(text: String): NSData {
        val bytes = text.encodeToByteArray()
        return bytes.usePinned { pinned -> NSData.create(bytes = if (bytes.isEmpty()) null else pinned.addressOf(0), length = bytes.size.toULong()) }
    }

    private fun writeFile(path: String, text: String) {
        assertTrue(NSFileManager.defaultManager.createFileAtPath(path, contents = data(text), attributes = null))
    }

    @Test fun theExportWritesTheCodesToATemporaryFileWithCompleteProtectionAndRemovesItWhenThePickerEnds() {
        var writtenPath: String? = null
        var writtenOptions: ULong? = null
        var exportedUrl: NSURL? = null
        var endExport: (() -> Unit)? = null
        val removed = mutableListOf<String>()
        var finished = 0
        val exporter = TextFileExporter(
            directory = "/tmp/viptv-1678/",
            presenter = { UIViewController() },
            write = { path, _, options -> writtenPath = path; writtenOptions = options; true },
            remove = { removed += it },
            export = { _, url, onEnd -> exportedUrl = url; endExport = onEnd; Any() },
        )
        removed.clear()
        exporter.save("viptv-recovery-code.txt", "K7QX-2M9D-WF4R-8HTN\nhttps://tv.example/\n") { finished++ }
        assertEquals("/tmp/viptv-1678/viptv-recovery-code.txt", writtenPath)
        assertEquals<ULong?>(NSDataWritingFileProtectionComplete, writtenOptions)
        assertEquals("viptv-recovery-code.txt", exportedUrl?.lastPathComponent)
        assertEquals(0, finished)
        assertTrue(removed.isEmpty())
        endExport!!.invoke()
        assertEquals(listOf("/tmp/viptv-1678/viptv-recovery-code.txt"), removed)
        assertEquals(1, finished)
    }

    @Test fun theRealTemporaryFileHoldsTheCodesAndIsDeletedWhenThePickerEnds() {
        val directory = temporaryDirectory()
        val path = "$directory/viptv-recovery-code.txt"
        val text = "K7QX-2M9D-WF4R-8HTN\nhttps://tv.example/\n"
        var fileText: String? = null
        var endExport: (() -> Unit)? = null
        var finished = 0
        val exporter = TextFileExporter(
            directory = directory,
            presenter = { UIViewController() },
            export = { _, _, onEnd ->
                fileText = NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)
                endExport = onEnd
                Any()
            },
        )
        exporter.save("viptv-recovery-code.txt", text) { finished++ }
        assertEquals(text, fileText)
        assertTrue(NSFileManager.defaultManager.fileExistsAtPath(path))
        endExport!!.invoke()
        assertFalse(NSFileManager.defaultManager.fileExistsAtPath(path))
        assertEquals(1, finished)
        NSFileManager.defaultManager.removeItemAtPath(directory, null)
    }

    @Test fun aLeftoverFileFromAKilledRunIsDeletedWhenTheExporterIsCreated() {
        val directory = temporaryDirectory()
        val path = "$directory/viptv-recovery-code.txt"
        writeFile(path, "K7QX-2M9D-WF4R-8HTN\n")
        assertTrue(NSFileManager.defaultManager.fileExistsAtPath(path))
        TextFileExporter(directory = directory)
        assertFalse(NSFileManager.defaultManager.fileExistsAtPath(path))
        NSFileManager.defaultManager.removeItemAtPath(directory, null)
    }

    @Test fun aFailedWriteFinishesWithoutPresentingOrLeavingAnything() {
        var exported = false
        val removed = mutableListOf<String>()
        var finished = 0
        val exporter = TextFileExporter(
            directory = "/tmp/viptv-1678/",
            presenter = { UIViewController() },
            write = { _, _, _ -> false },
            remove = { removed += it },
            export = { _, _, _ -> exported = true; Any() },
        )
        removed.clear()
        exporter.save("viptv-recovery-code.txt", "codes") { finished++ }
        assertFalse(exported)
        assertTrue(removed.isEmpty())
        assertEquals(1, finished)
    }

    @Test fun withoutAPresenterOrWithAFailedPresentationTheFileIsDeletedAndTheSaveFinishes() {
        val removed = mutableListOf<String>()
        var finished = 0
        val unavailable = TextFileExporter(
            directory = "/tmp/viptv-1678/",
            presenter = { null },
            write = { _, _, _ -> true },
            remove = { removed += it },
            export = { _, _, _ -> fail("there is no window to present from") },
        )
        removed.clear()
        unavailable.save("viptv-recovery-code.txt", "codes") { finished++ }
        assertEquals(listOf("/tmp/viptv-1678/viptv-recovery-code.txt"), removed)
        assertEquals(1, finished)

        removed.clear()
        finished = 0
        val refused = TextFileExporter(
            directory = "/tmp/viptv-1678/",
            presenter = { UIViewController() },
            write = { _, _, _ -> true },
            remove = { removed += it },
            export = { _, _, _ -> null },
        )
        removed.clear()
        refused.save("viptv-recovery-code.txt", "codes") { finished++ }
        assertEquals(listOf("/tmp/viptv-1678/viptv-recovery-code.txt"), removed)
        assertEquals(1, finished)
    }

    @Test fun theOpenSessionOutlivesThePageThatStartedIt() {
        val directory = temporaryDirectory()
        val path = "$directory/viptv-recovery-code.txt"
        var endExport: (() -> Unit)? = null
        var exports = 0
        var finished = 0
        val previous = TextFileExport.exporter
        TextFileExport.exporter = TextFileExporter(
            directory = directory,
            presenter = { UIViewController() },
            export = { _, _, onEnd ->
                exports++
                endExport = onEnd
                DocumentExportDelegate(onEnd)
            },
        )
        try {
            var saver: TextFileSaver? = platformTextFileSaver()
            saver!!.save("viptv-recovery-code.txt", "K7QX-2M9D-WF4R-8HTN\n") { finished++ }
            saver = null
            GC.collect()
            assertTrue(NSFileManager.defaultManager.fileExistsAtPath(path))
            assertEquals(1, exports)
            assertEquals(0, finished)
            var ignored = 0
            platformTextFileSaver().save("viptv-recovery-code.txt", "second") { ignored++ }
            assertEquals(1, ignored, "the process-wide exporter still holds the open picker")
            assertEquals(1, exports)
            assertEquals(0, finished)
            endExport!!.invoke()
            assertFalse(NSFileManager.defaultManager.fileExistsAtPath(path))
            assertEquals(1, finished)
        } finally {
            TextFileExport.exporter = previous
            NSFileManager.defaultManager.removeItemAtPath(directory, null)
        }
    }

    @Test fun pickingCancellingAndDismissingAllEndTheExport() {
        val directory = temporaryDirectory()
        val path = "$directory/viptv-recovery-code.txt"
        writeFile(path, "K7QX-2M9D-WF4R-8HTN\n")
        val picker = UIDocumentPickerViewController(forExportingURLs = listOf(NSURL.fileURLWithPath(path)), asCopy = true)
        val presentation = UIPresentationController(presentedViewController = picker, presentingViewController = null)
        listOf<(DocumentExportDelegate) -> Unit>(
            { it.documentPicker(picker, didPickDocumentsAtURLs = emptyList<Any>()) },
            { it.documentPickerWasCancelled(picker) },
            { it.presentationControllerDidDismiss(presentation) },
        ).forEach { trigger ->
            var ended = 0
            val delegate = DocumentExportDelegate { ended++ }
            trigger(delegate)
            assertEquals(1, ended)
        }
        NSFileManager.defaultManager.removeItemAtPath(directory, null)
    }

    @Test fun aWindowWhoseRootAlreadyPresentsSomethingRefusesToPresentThePicker() {
        val modal = UIViewController()
        assertFalse(blocksPresentation(null))
        assertTrue(blocksPresentation(modal) { false })
        assertFalse(blocksPresentation(modal) { true })
    }

    @Test fun aSecondSaveWhileThePickerIsOpenIsIgnored() {
        val removed = mutableListOf<String>()
        var firstFinished = 0
        var secondFinished = 0
        var endExport: (() -> Unit)? = null
        val exporter = TextFileExporter(
            directory = "/tmp/viptv-1678/",
            presenter = { UIViewController() },
            write = { _, _, _ -> true },
            remove = { removed += it },
            export = { _, _, onEnd -> endExport = onEnd; Any() },
        )
        removed.clear()
        exporter.save("viptv-recovery-code.txt", "first") { firstFinished++ }
        exporter.save("viptv-recovery-code.txt", "second") { secondFinished++ }
        assertEquals(0, firstFinished)
        assertEquals(1, secondFinished, "the second save finishes at once")
        assertEquals(0, removed.size)
        endExport!!.invoke()
        assertEquals(1, firstFinished)
        assertEquals(1, removed.size)
    }
}