@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package org.viptv.app.player

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.interpretObjCPointerOrNull
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import platform.Foundation.NSKeyValueObservingOptionNew
import platform.Foundation.NSSelectorFromString
import platform.Foundation.addObserver
import platform.Foundation.removeObserver
import platform.darwin.NSObject
import platform.objc.class_addMethod
import platform.objc.object_getClass

private class KeyValueObserver(val changed: () -> Unit) : NSObject()

private val observeValue = staticCFunction { observer: COpaquePointer?, _: COpaquePointer?, _: COpaquePointer?, _: COpaquePointer?, _: COpaquePointer?, _: COpaquePointer? ->
    observer?.let { interpretObjCPointerOrNull<KeyValueObserver>(it.rawValue) }?.changed?.invoke()
    Unit
}

// Kotlin can't override observeValueForKeyPath, so the class receives it from the Objective-C runtime. The change can arrive on any thread.
internal class KeyValueObservation(private val target: NSObject, private val keyPath: String, changed: () -> Unit) {
    private var observer: KeyValueObserver? = KeyValueObserver(changed).also {
        class_addMethod(object_getClass(it), NSSelectorFromString("observeValueForKeyPath:ofObject:change:context:"), observeValue.reinterpret(), "v@:@@@^v")
        target.addObserver(it, forKeyPath = keyPath, options = NSKeyValueObservingOptionNew, context = null)
    }

    fun stop() {
        observer?.let { target.removeObserver(it, forKeyPath = keyPath) }
        observer = null
    }
}
