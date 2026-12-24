@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app

import org.viptv.app.components.DocumentExportDelegate
import org.viptv.app.components.TextFileExporter
import org.viptv.app.components.topViewController
import platform.Foundation.NSDataWritingFileProtectionComplete
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUUID
import platform.Foundation.stringWithContentsOfFile
import platform.UIKit.*
import kotlin.test.*

class TextFileSaverIosTest {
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
        val directory = NSTemporaryDirectory().trimEnd('/') + "/viptv-1678-" + NSUUID().UUIDString
        assertTrue(NSFileManager.defaultManager.createDirectoryAtPath(directory, true, null, null))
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

    @Test fun aFailedWriteFinishesWithoutPresentingOrLeavingAnything() {
        var exported = false
        var finished = 0
        val exporter = TextFileExporter(
            directory = "/tmp/viptv-1678/",
            presenter = { UIViewController() },
            write = { _, _, _ -> false },
            remove = { fail("nothing was written, so there is nothing to delete") },
            export = { _, _, _ -> exported = true; Any() },
        )
        exporter.save("viptv-recovery-code.txt", "codes") { finished++ }
        assertFalse(exported)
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
        refused.save("viptv-recovery-code.txt", "codes") { finished++ }
        assertEquals(listOf("/tmp/viptv-1678/viptv-recovery-code.txt"), removed)
        assertEquals(1, finished)
    }

    @Test fun pickingCancellingAndDismissingAllEndTheExport() {
        val picker = UIDocumentPickerViewController(forExportingURLs = listOf(NSURL.fileURLWithPath("/tmp/viptv-1678/viptv-recovery-code.txt")), asCopy = true)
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
    }

    @Test fun thePickerPresentsFromTheTopMostController() {
        val root = UIViewController()
        val modal = UIViewController()
        val sheet = UIViewController()
        val presented: (UIViewController) -> UIViewController? = { if (it == root) modal else if (it == modal) sheet else null }
        assertTrue(topViewController(root, presented) == sheet)
        assertTrue(topViewController(root) { null } == root)
    }

    @Test fun startingASecondSaveEndsTheOneStillOpen() {
        val removed = mutableListOf<String>()
        var firstFinished = 0
        var secondFinished = 0
        val ends = mutableListOf<() -> Unit>()
        val exporter = TextFileExporter(
            directory = "/tmp/viptv-1678/",
            presenter = { UIViewController() },
            write = { _, _, _ -> true },
            remove = { removed += it },
            export = { _, _, onEnd -> ends += onEnd; Any() },
        )
        exporter.save("viptv-recovery-code.txt", "first") { firstFinished++ }
        exporter.save("viptv-recovery-code.txt", "second") { secondFinished++ }
        assertEquals(1, firstFinished)
        assertEquals(0, secondFinished)
        assertEquals(1, removed.size)
        ends.first().invoke()
        assertEquals(1, firstFinished)
        assertEquals(0, secondFinished)
        assertEquals(1, removed.size)
        ends.last().invoke()
        assertEquals(1, secondFinished)
        assertEquals(2, removed.size)
    }
}
