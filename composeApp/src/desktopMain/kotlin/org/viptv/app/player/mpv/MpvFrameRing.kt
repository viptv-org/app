package org.viptv.app.player.mpv

import java.util.concurrent.atomic.AtomicLong

// Triple buffer: the producer only writes [back], the consumer only reads [front], and the newest
// finished frame waits in the middle slot until the consumer swaps it in.
internal class MpvFrameRing {
    private val middle = AtomicLong(1)
    var back = 2; private set
    var front = 0; private set

    fun publish(subtitleRevision: Long = 0L) {
        val published = (subtitleRevision shl REVISION_SHIFT) or FRESH or back.toLong()
        back = (middle.getAndSet(published) and SLOT).toInt()
    }

    fun acquire(subtitleRevision: Long = 0L): Boolean {
        while (true) {
            val available = middle.get()
            // Swapping out the front before checking the revision lets GL overwrite the displayed image.
            if (available and FRESH == 0L || available ushr REVISION_SHIFT != subtitleRevision) return false
            if (middle.compareAndSet(available, front.toLong())) {
                front = (available and SLOT).toInt()
                return true
            }
        }
    }

    private companion object {
        const val SLOT = 3L
        const val FRESH = 4L
        const val REVISION_SHIFT = 3
    }
}
