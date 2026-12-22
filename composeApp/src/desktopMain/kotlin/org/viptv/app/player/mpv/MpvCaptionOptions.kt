package org.viptv.app.player.mpv

import org.viptv.app.player.CaptionBacking

// libass draws no box unless its border style says so, and None has to say it too.
internal fun mpvCaptionBackingOptions(backing: CaptionBacking): List<Pair<String, String>> = when (backing) {
    is CaptionBacking.Box -> listOf("sub-back-color" to mpvSubtitleColour(backing.argb), "sub-border-style" to "background-box")
    CaptionBacking.Outline -> listOf("sub-back-color" to mpvSubtitleColour(0), "sub-border-style" to "outline-and-shadow")
}
