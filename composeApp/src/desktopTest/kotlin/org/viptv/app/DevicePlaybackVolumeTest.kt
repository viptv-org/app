package org.viptv.app

import kotlin.test.Test
import kotlin.test.assertEquals
import org.viptv.app.features.settings.DevicePlaybackState
import org.viptv.app.features.settings.DeviceRecordStore

class DevicePlaybackVolumeTest {
    private class MemoryStore : DeviceRecordStore {
        var raw: String? = null
        override fun read(): String? = raw
        override fun write(value: String) { raw = value }
    }

    @Test
    fun volumeAndUnmutedLevelPersistAcrossRestarts() {
        val store = MemoryStore()
        val firstSession = DevicePlaybackState(store)
        assertEquals(1f, firstSession.value.volume)

        firstSession.setVolume(0.35f)
        val nextEpisodeOrRestart = DevicePlaybackState(store)
        assertEquals(0.35f, nextEpisodeOrRestart.value.volume)
        assertEquals(0.35f, nextEpisodeOrRestart.value.unmutedVolume)

        // Muting preserves unmutedVolume across restart
        nextEpisodeOrRestart.setVolume(0f, 0.35f)
        val reopenedMuted = DevicePlaybackState(store)
        assertEquals(0f, reopenedMuted.value.volume)
        assertEquals(0.35f, reopenedMuted.value.unmutedVolume)
    }
}
