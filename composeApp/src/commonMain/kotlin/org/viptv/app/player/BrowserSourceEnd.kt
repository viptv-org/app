package org.viptv.app.player

// A browser puts a film whose source was cut at its full length before it says "pause" and "ended".
internal class BrowserSourceEnd(private val input: PlaybackInput, private val onTv: () -> Boolean = { false }) {
    private var placeMillis = input.positionMillis
    private var lengthMillis = input.durationMillis?.let { input.mediaSeekPosition(it) }

    // A file that names no length gets one from the browser where the reading stopped, so only the first answer is the file's own.
    fun loaded(lengthMillis: Long?) { if (lengthMillis != null) this.lengthMillis = lengthMillis }

    fun sought(positionMillis: Long) { placeMillis = positionMillis }

    fun progress(positionMillis: Long, lengthMillis: Long?, ended: Boolean): PlayerFact? {
        if (ended && isCut()) return null
        placeMillis = positionMillis
        return input.mediaProgress(positionMillis, lengthMillis)
    }

    fun paused(ended: Boolean): PlayerFact? = PlayerFact.Status("Paused").takeUnless { ended && isCut() }

    fun ended(): PlayerFact {
        if (!isCut()) return PlayerFact.Status("Ended")
        input.failureDetail = PlaybackErrorDetail(SOURCE_CUT)
        return PlayerFact.Failed
    }

    // A page that slept while the TV played last heard a place far behind the TV's own end.
    private fun isCut(): Boolean = !input.live && !input.isHlsPlaylist() && !onTv() &&
        endsAtACut(placeMillis, lengthMillis, FileSize.Undeclared, damaged = false)
}
