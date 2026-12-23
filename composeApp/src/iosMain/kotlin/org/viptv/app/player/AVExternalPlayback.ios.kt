@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionPortAirPlay
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.currentRoute
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerStatusFailed
import platform.AVFoundation.externalPlaybackActive
import platform.AVFoundation.pause
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.Foundation.NSNotificationCenter

internal class AVExternalPlaybackSignal(private val player: AVPlayer) : ExternalPlaybackSignal {
    private val center = NSNotificationCenter.defaultCenter
    private var observation: KeyValueObservation? = null
    private var route: Any? = null

    override val active: Boolean get() = player.externalPlaybackActive
    override val screenName: String? get() = AVAudioSession.sharedInstance().currentRoute.outputs
        .mapNotNull { it as? AVAudioSessionPortDescription }.firstOrNull { it.portType == AVAudioSessionPortAirPlay }?.portName

    override fun start(changed: () -> Unit) {
        stop()
        observation = KeyValueObservation(player, "externalPlaybackActive") { onMainThread(changed) }
        route = center.addObserverForName(AVAudioSessionRouteChangeNotification, `object` = null, queue = null) { _ -> onMainThread(changed) }
    }

    override fun stop() {
        observation?.stop()
        observation = null
        route?.let(center::removeObserver)
        route = null
    }
}

// A different AVPlayer would take the picture off the TV, or close the system's window, between two titles.
internal class AVPlayerSupply(private val pictureElsewhere: () -> Boolean) {
    private var last: AVPlayer? = null

    fun next(): AVPlayer {
        last?.takeIf { pictureElsewhere() && it.status != AVPlayerStatusFailed }?.let { return it }
        release()
        return AVPlayer().also { last = it }
    }

    fun silence() { last?.pause() }

    fun release() {
        last?.replaceCurrentItemWithPlayerItem(null)
        last = null
    }
}
