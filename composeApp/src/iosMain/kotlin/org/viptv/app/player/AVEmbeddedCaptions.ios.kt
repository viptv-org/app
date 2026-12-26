@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.cinterop.CValue
import platform.AVFoundation.*
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.NSAttributedString
import platform.darwin.NSObject
import platform.darwin.dispatch_get_main_queue
import kotlin.math.abs

internal fun embeddedCaptionText(cues: List<String>): String = cues.filter { it.isNotEmpty() }.joinToString("\n")

private const val LongestCueSeconds = 10.0

internal class AVCaptionLayer {
    private enum class Mode { Initial, Embedded, External, Hidden }

    var text by mutableStateOf("")
        private set
    private var mode = Mode.Initial
    private var external = ""
    private var embedded = ""
    private var embeddedSeconds: Double? = null
    private var closed = false
    var onExternalScreen = false
        private set

    private fun publish() {
        text = when {
            closed || onExternalScreen -> ""
            mode == Mode.External -> external
            mode == Mode.Embedded -> embedded
            else -> ""
        }
    }

    fun reset() {
        if (closed) return
        mode = Mode.Initial; external = ""; embedded = ""; embeddedSeconds = null; publish()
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

    fun leavePhone() {
        if (closed) return
        onExternalScreen = true; publish()
    }

    // Nothing promises that cues still arrive while the TV plays, so an old one may have ended there.
    fun returnToPhone(seconds: Double?) {
        if (closed) return
        val delivered = embeddedSeconds
        if (seconds != null && delivered != null && abs(seconds - delivered) > LongestCueSeconds) embedded = ""
        onExternalScreen = false; publish()
    }

    fun deliverEmbedded(cues: List<String>, seconds: Double? = null) {
        if (closed || mode == Mode.External || mode == Mode.Hidden) return
        mode = Mode.Embedded
        embeddedSeconds = seconds
        embedded = embeddedCaptionText(cues); publish()
    }

    fun flushEmbedded() {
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
    private data class Transition(val at: Double, val cues: List<String>)
    private val transitions = ArrayDeque<Transition>()
    private var shown: Transition? = null
    private var subtitleTime: Double? = null

    private fun clearTransitions() {
        transitions.clear()
        shown = null
        subtitleTime = null
    }

    fun resetTiming() {
        clearTransitions()
        captions.flushEmbedded()
    }

    fun render(seconds: Double) {
        if (closed || captions.onExternalScreen || !seconds.isFinite()) return
        subtitleTime = seconds
        val next = transitions.lastOrNull { it.at <= seconds }
        if (next !== shown) {
            shown = next
            if (next != null) captions.deliverEmbedded(next.cues, next.at) else captions.flushEmbedded()
        }
        while (transitions.size > 1 && transitions[1].at < seconds - 25) transitions.removeFirst()
    }

    fun attach(item: AVPlayerItem) {
        if (closed) return
        detach()
        captions.reset()
        connect(item)
    }

    fun follow(onExternalScreen: Boolean) {
        if (closed || onExternalScreen == captions.onExternalScreen) return
        val current = item
        val seconds = itemTime()
        disconnect()
        if (onExternalScreen) captions.leavePhone()
        else captions.returnToPhone(seconds)
        current?.let(::connect)
    }

    private fun itemTime() = item?.let { CMTimeGetSeconds(it.currentTime()) }?.takeIf { it.isFinite() }

    // AVPlayerItem reads suppressesPlayerRendering when an output is added, so a change needs another output.
    private fun connect(item: AVPlayerItem) {
        val legible = AVPlayerItemLegibleOutput()
        legible.suppressesPlayerRendering = !captions.onExternalScreen
        if (!captions.onExternalScreen) legible.advanceIntervalForDelegateInvocation = (OFFSET_LIMIT_US / 1_000_000).toDouble()
        legible.setDelegate(this, dispatch_get_main_queue())
        item.addOutput(legible)
        output = legible
        this.item = item
    }

    private fun disconnect() {
        output?.setDelegate(null, null)
        val currentItem = item
        val currentOutput = output
        if (currentItem != null && currentOutput != null) currentItem.removeOutput(currentOutput)
        output = null
        item = null
        clearTransitions()
    }

    fun detach() {
        disconnect()
        captions.flushEmbedded()
    }

    fun close() {
        if (closed) return
        closed = true
        detach()
        captions.hide()
    }

    override fun legibleOutput(output: AVPlayerItemLegibleOutput, didOutputAttributedStrings: List<*>, nativeSampleBuffers: List<*>, forItemTime: CValue<CMTime>) {
        if (closed || output != this.output) return
        val at = CMTimeGetSeconds(forItemTime).takeIf { it.isFinite() } ?: return
        val cues = didOutputAttributedStrings.mapNotNull { (it as? NSAttributedString)?.string }
        if (captions.onExternalScreen) {
            captions.deliverEmbedded(cues, at)
            return
        }
        val transition = Transition(at, cues)
        if (transitions.lastOrNull()?.at?.let { it > at } == true) {
            val insertion = transitions.indexOfFirst { it.at >= at }
            if (transitions[insertion].at == at) transitions[insertion] = transition else transitions.add(insertion, transition)
        } else if (transitions.lastOrNull()?.at == at) transitions[transitions.lastIndex] = transition
        else transitions.addLast(transition)
        if (transitions.size > 512) transitions.removeFirst()
        // A paused player may never send another clock tick for this delivery.
        render(subtitleTime ?: itemTime() ?: 0.0)
    }

    override fun outputSequenceWasFlushed(output: AVPlayerItemOutput) {
        if (closed || output != this.output) return
        resetTiming()
    }
}
