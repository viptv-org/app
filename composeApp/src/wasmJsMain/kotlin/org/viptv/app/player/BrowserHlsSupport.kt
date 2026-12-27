@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import org.w3c.dom.HTMLVideoElement

@JsFun("""video => { try { return video.canPlayType('application/vnd.apple.mpegurl') !== ''; } catch (_) { return false; } }""")
internal external fun browserNativeHlsSupported(video: HTMLVideoElement): Boolean
