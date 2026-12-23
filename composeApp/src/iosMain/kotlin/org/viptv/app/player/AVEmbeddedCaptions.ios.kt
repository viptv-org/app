@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.cinterop.CValue
import kotlinx.cinterop.objcPtr
import platform.AVFoundation.*
import platform.CoreMedia.CMTime
import platform.Foundation.NSAttributedString
import platform.Foundation.NSLog
import platform.darwin.NSObject
import platform.darwin.dispatch_get_main_queue

internal fun embeddedCaptionText(cues: List<String>): String = cues.filter { it.isNotEmpty() }.joinToString("\n")

internal class AVCaptionLayer {
    private enum class Mode { Initial, Embedded, External, Hidden }

    var text by mutableStateOf("")
        private set
    private var mode = Mode.Initial
    private var external = ""
    private var embedded = ""
    private var closed = false

    private fun publish() {
        text = when {
            closed -> ""
            mode == Mode.External -> external
            mode == Mode.Embedded -> embedded
            else -> ""
        }
        NSLog("VIPTVFC publish mode=${mode.name} text=${text.length}")
    }

    fun reset() {
        if (closed) return
        mode = Mode.Initial; external = ""; embedded = ""; publish()
    }

    fun showExternal() {
        if (closed) return
        mode = Mode.External; external = ""; embedded = ""; publish()
    }

    fun showEmbedded() {
        if (closed || mode == Mode.Embedded) return
        mode = Mode.Embedded; external = ""; embedded = ""; publish()
    }

    fun selectEmbedded() {
        if (closed) return
        mode = Mode.Embedded; external = ""; embedded = ""; publish()
    }

    fun clearExternal() {
        if (closed || mode != Mode.External) return
        mode = Mode.Hidden; external = ""; embedded = ""; publish()
    }

    fun hide() {
        if (closed) return
        mode = Mode.Hidden; external = ""; embedded = ""; publish()
    }

    fun setExternal(value: String) {
        if (closed || mode != Mode.External) return
        external = value; publish()
    }

    fun deliverEmbedded(cues: List<String>) {
        NSLog("VIPTVFC deliverEmbedded mode=${mode.name} cues=${cues.size}")
        if (closed || mode == Mode.External || mode == Mode.Hidden) return
        mode = Mode.Embedded
        embedded = embeddedCaptionText(cues); publish()
    }

    fun flushEmbedded() {
        NSLog("VIPTVFC flushEmbedded mode=${mode.name}")
        if (closed || mode != Mode.Embedded) return
        embedded = ""; publish()
    }

    fun close() {
        closed = true; mode = Mode.Hidden; external = ""; embedded = ""; publish()
    }
}

internal class AVEmbeddedCaptions(private val captions: AVCaptionLayer) : NSObject(), AVPlayerItemLegibleOutputPushDelegateProtocol {
    private var output: AVPlayerItemLegibleOutput? = null
    private var item: AVPlayerItem? = null
    private var closed = false

    fun attach(item: AVPlayerItem) {
        NSLog("VIPTVFC attach closed=$closed")
        if (closed) return
        detach()
        captions.reset()
        val legible = AVPlayerItemLegibleOutput()
        legible.suppressesPlayerRendering = true
        legible.setDelegate(this, dispatch_get_main_queue())
        item.addOutput(legible)
        output = legible
        this.item = item
    }

    fun detach() {
        output?.setDelegate(null, null)
        val currentItem = item
        val currentOutput = output
        if (currentItem != null && currentOutput != null) currentItem.removeOutput(currentOutput)
        output = null
        item = null
    }

    fun close() {
        if (closed) return
        closed = true
        detach()
        captions.hide()
    }

    override fun legibleOutput(output: AVPlayerItemLegibleOutput, didOutputAttributedStrings: List<*>, nativeSampleBuffers: List<*>, forItemTime: CValue<CMTime>) {
        NSLog("VIPTVFC legibleOutput count=${didOutputAttributedStrings.size} match=${output.objcPtr() == this.output?.objcPtr()}")
        if (closed || output != this.output) return
        captions.deliverEmbedded(didOutputAttributedStrings.mapNotNull { (it as? NSAttributedString)?.string })
    }

    override fun outputSequenceWasFlushed(output: AVPlayerItemOutput) {
        NSLog("VIPTVFC flushed match=${output.objcPtr() == this.output?.objcPtr()}")
        if (closed || output != this.output) return
        captions.flushEmbedded()
    }
}
