@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlin.test.*

private const val scope = "https://media.example/media/viewer/token/"
private const val index = scope + "index.m3u8"
private const val master = scope + "master.m3u8"
private const val audio = scope + "audio.m3u8"
private const val refusal = """{"error":{"code":"compatible_delivery_required"}}"""

class BrowserHlsErrorsTest {
    @Test fun aRefusalIsRecognizedAtManifestLoadAndOnAChildPlaylistBeforeHlsDeclaresItFatal() {
        for ((entry, detail, refused) in listOf(
            Triple(index, "manifestLoadError", index),
            Triple(master, "manifestLoadError", master),
            Triple(master, "levelLoadError", index),
            Triple(master, "audioTrackLoadError", audio),
        )) {
            val input = PlaybackInput("id", entry)
            var retries = 0
            input.retryWithVideoConversion = { retries++ }
            val errors = BrowserHlsErrors(input) { fail("A refused copy should reopen before failing") }
            val hls = testHls()
            errors.attach(hls)
            signal(hls, detail == "manifestLoadError", detail, refused, refused, 406, refusal)
            errors.mediaFailed(4)
            assertEquals(1, retries)
            errors.close()
            assertFalse(listening(hls))
        }
    }

    @Test fun aPlayRejectionOrMediaErrorBeforeThePlaylistEventCannotHideTheRefusal() {
        for (code in listOf(null, 2, 4)) {
            val input = PlaybackInput("id", master)
            var retries = 0
            input.retryWithVideoConversion = { retries++ }
            val errors = BrowserHlsErrors(input) { fail("The HLS response still owns this error") }
            val hls = testHls()
            errors.attach(hls)
            try {
                errors.mediaFailed(code)
                signal(hls, false, "levelLoadError", index, index, 406, refusal)
                assertEquals(1, retries)
            } finally { errors.close() }
        }
    }

    @Test fun unrelatedResponsesAndOtherLeasesNeverRequestConversion() {
        fun failure(detail: String = "manifestLoadError", requested: String = index, received: String = index, status: Int = 406,
            body: String = refusal) {
            val input = PlaybackInput("id", index)
            input.retryWithVideoConversion = { fail("Unexpected video conversion") }
            var failures = 0
            val errors = BrowserHlsErrors(input) { failures++ }
            val hls = testHls()
            errors.attach(hls)
            signal(hls, false, detail, requested, received, status, body)
            assertEquals(0, failures)
            signal(hls, true, detail, requested, received, status, body)
            assertEquals(1, failures)
            errors.close()
        }
        failure(status = 403)
        failure(status = 0)
        failure(body = "Not Acceptable")
        failure(body = """{"error":{"code":"other"}}""")
        failure(detail = "fragLoadError")
        failure(detail = "audioTrackLoadError", requested = audio, received = audio)
        failure(detail = "levelLoadError", requested = master, received = master)
        failure(requested = master, received = master)
        failure(requested = scope + "index_vtt.m3u8", received = scope + "index_vtt.m3u8")
        failure(requested = scope + "segment-1.ts")
        failure(received = "https://elsewhere.example/index.m3u8")
        failure(received = index.replace("viewer", "other"))
    }

    @Test fun anUnconfirmedMediaErrorEventuallyFailsWithoutProbingUnderHlsJs() = runTest {
        val input = PlaybackInput("id", master)
        val outcome = CompletableDeferred<Boolean>()
        input.retryWithVideoConversion = { outcome.complete(true) }
        val errors = BrowserHlsErrors(input) { outcome.complete(false) }
        val probe = interceptPlaylist(index, refusal)
        try {
            errors.attach(testHls())
            errors.mediaFailed(4)
            assertFalse(outcome.await())
            assertEquals(0, probeCount(probe))
        } finally { errors.close(); releaseProbe(probe) }
    }

    @Test fun aHiddenNativeErrorChecksJustTheOwnedIndexOnceWithoutCredentials() = runTest {
        val input = PlaybackInput("id", scope + "master.m3u8")
        val outcome = CompletableDeferred<Boolean>()
        input.retryWithVideoConversion = { outcome.complete(true) }
        val errors = BrowserHlsErrors(input) { outcome.complete(false) }
        val probe = interceptPlaylist(index, refusal)
        try {
            errors.mediaFailed(4)
            errors.mediaFailed(4)
            assertTrue(outcome.await())
            assertEquals(1, probeCount(probe))
        } finally { errors.close(); releaseProbe(probe) }
    }

    @Test fun closingNativePlaybackCancelsTheCheckAndUnmanagedMediaNeverStartsOne() {
        val probe = interceptPlaylist(index, refusal)
        try {
            val direct = BrowserHlsErrors(PlaybackInput("direct", index)) {}
            direct.mediaFailed(4)
            direct.close()
            assertEquals(0, probeCount(probe))
            val input = PlaybackInput("id", index)
            input.retryWithVideoConversion = { fail("A closed input cannot retry") }
            val errors = BrowserHlsErrors(input) { fail("A closed input cannot report failure") }
            errors.mediaFailed(2)
            errors.close()
            assertEquals(1, probeCount(probe))
            assertTrue(probeAborted(probe))
        } finally { releaseProbe(probe) }
    }
}

@JsFun("""() => ({on(_, listener) {this.listener = listener;}, off(_, listener) {if(this.listener === listener) this.listener = null;}})""")
private external fun testHls(): Hls

@JsFun("""hls => !!hls.listener""")
private external fun listening(hls: Hls): Boolean

@JsFun("""(hls, fatal, details, url, received, status, body) => {
 hls.listener('error', {fatal, type: 'networkError', details, url, response: {code: status},
   networkDetails: {status, responseURL: received, responseText: body}});
}""")
private external fun signal(hls: Hls, fatal: Boolean, details: String, url: String, received: String, status: Int, body: String)

@JsFun("""(expected, body) => {
 const probe = {original: globalThis.fetch, calls: 0};
 globalThis.fetch = (url, options) => {
   probe.calls++;
   probe.signal = options.signal;
   if (url !== expected || options.credentials !== 'omit' || options.redirect !== 'error' ||
       options.referrerPolicy !== 'no-referrer' || !options.signal) return Promise.reject();
   return Promise.resolve({url, status: 406, json: () => Promise.resolve(JSON.parse(body))});
 };
 return probe;
}""")
private external fun interceptPlaylist(expected: String, body: String): JsAny

@JsFun("""probe => probe.calls""")
private external fun probeCount(probe: JsAny): Int

@JsFun("""probe => probe.signal?.aborted === true""")
private external fun probeAborted(probe: JsAny): Boolean

@JsFun("""probe => {globalThis.fetch = probe.original;}""")
private external fun releaseProbe(probe: JsAny)
