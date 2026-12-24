@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGRectGetMidX
import platform.CoreGraphics.CGRectGetMidY
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSData
import platform.Foundation.NSDataWritingFileProtectionComplete
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.create
import platform.Foundation.writeToFile
import platform.UIKit.*
import platform.darwin.NSObject

@Composable
internal actual fun rememberPlatformTextFileSaver(): TextFileSaver? = remember {
    val exporter = TextFileExporter()
    TextFileSaver { name, text, finished -> exporter.save(name, text, finished) }
}

internal class TextFileExporter(
    private val directory: String = NSTemporaryDirectory(),
    private val presenter: () -> UIViewController? = ::documentPresenter,
    private val write: (String, NSData, ULong) -> Boolean = { path, data, options -> data.writeToFile(path, options, null) },
    private val remove: (String) -> Unit = { path -> NSFileManager.defaultManager.removeItemAtPath(path, null) },
    private val export: (UIViewController, NSURL, () -> Unit) -> Any? = ::presentDocument,
) {
    private var session: Session? = null
    private var retainedDelegate: Any? = null

    fun save(name: String, text: String, finished: () -> Unit) {
        session?.end?.invoke()
        val path = directory.trimEnd('/') + "/" + name
        val bytes = text.encodeToByteArray()
        val data = bytes.usePinned { pinned -> NSData.create(bytes = if (bytes.isEmpty()) null else pinned.addressOf(0), length = bytes.size.toULong()) }
        if (!write(path, data, NSDataWritingFileProtectionComplete)) {
            finished()
            return
        }
        val url = NSURL.fileURLWithPath(path)
        val started = Session(path, remove, finished) {
            if (session == it) {
                session = null
                retainedDelegate = null
            }
        }
        session = started
        val host = presenter()
        val delegate = host?.let { runCatching { export(it, url, started.end) }.getOrNull() }
        if (delegate == null) {
            started.end()
            return
        }
        if (!started.ended) retainedDelegate = delegate
    }

    private class Session(
        private val path: String,
        private val remove: (String) -> Unit,
        private val finished: () -> Unit,
        private val clear: (Session) -> Unit,
    ) {
        var ended = false
        val end: () -> Unit = {
            if (!ended) {
                ended = true
                clear(this)
                remove(path)
                finished()
            }
        }
    }
}

internal class DocumentExportDelegate(private val onEnd: () -> Unit) : NSObject(),
    UIDocumentPickerDelegateProtocol, UIAdaptivePresentationControllerDelegateProtocol {
    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) = onEnd()
    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = onEnd()
    override fun presentationControllerDidDismiss(presentationController: UIPresentationController) = onEnd()
}

private fun presentDocument(host: UIViewController, url: NSURL, onEnd: () -> Unit): Any? {
    if (host.presentedViewController != null) return null
    val picker = UIDocumentPickerViewController(forExportingURLs = listOf(url), asCopy = true)
    val delegate = DocumentExportDelegate(onEnd)
    picker.delegate = delegate
    val view = host.view
    val bounds = view.bounds
    picker.popoverPresentationController?.let { popover ->
        popover.sourceView = view
        popover.sourceRect = CGRectMake(CGRectGetMidX(bounds), CGRectGetMidY(bounds), 0.0, 0.0)
    }
    picker.presentationController?.delegate = delegate
    host.presentViewController(picker, animated = true) { picker.presentationController?.delegate = delegate }
    return delegate
}

private fun documentPresenter(): UIViewController? {
    val application = UIApplication.sharedApplication
    val scenes = application.connectedScenes.filterIsInstance<UIWindowScene>()
        .sortedBy { if (it.activationState == UISceneActivationStateForegroundActive) 0 else 1 }
    val windows = scenes.flatMap { it.windows.filterIsInstance<UIWindow>() }
    val window = windows.firstOrNull { it.keyWindow } ?: windows.firstOrNull { !it.hidden } ?: application.keyWindow
    return window?.rootViewController?.let { topViewController(it) }
}

internal fun topViewController(root: UIViewController, presented: (UIViewController) -> UIViewController? = { it.presentedViewController }): UIViewController {
    var current = root
    while (true) {
        current = presented(current) ?: return current
    }
}
