package org.viptv.app

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.viptv.app.updates.*
import kotlin.test.*

class AppUpdateFeedTest {
    private val feedUrl = "https://viptv.example/updates/android/update.json"
    private val sha = "ab".repeat(32)
    private fun json(vararg fields: Pair<String, Any?>) = fields.filter { it.second != null }.joinToString(",", "{", "}") { (key, value) ->
        "\"$key\":" + if (value is String) "\"$value\"" else value.toString()
    }
    private val good = arrayOf("version_code" to 1301, "version_name" to "0.1.301+abc1234",
        "url" to "https://viptv.example/updates/android/viptv-1301.apk", "sha256" to sha, "size" to 123456)

    @Test fun aCompleteFeedParsesWithItsOptionalFields() {
        val feed = parseUpdateFeed(json(*good, "notes" to "Faster Home", "min_supported_version_code" to 1200), feedUrl)
        assertEquals(UpdateFeed(1301, "0.1.301+abc1234", "https://viptv.example/updates/android/viptv-1301.apk", sha, 123456,
            "Faster Home", 1200), feed)
    }

    @Test fun optionalFieldsMayBeMissingAndUnknownFieldsAreIgnored() {
        val feed = parseUpdateFeed(json(*good, "channel" to "dev"), feedUrl)
        assertNull(feed.notes); assertNull(feed.minSupportedVersionCode)
    }

    @Test fun malformedJsonIsRejected() {
        assertFalse(assertFailsWith<UpdateFeedException> { parseUpdateFeed("{\"version_code\": \"many\"}", feedUrl) }.missing)
        assertFalse(assertFailsWith<UpdateFeedException> { parseUpdateFeed("{\"version_code\": 1", feedUrl) }.missing)
    }

    @Test fun aServerThatAnswersWithItsWebPageHasNoFeed() {
        assertTrue(assertFailsWith<UpdateFeedException> { parseUpdateFeed("<!doctype html><html></html>", feedUrl) }.missing)
    }

    @Test fun eachRequiredFieldIsRequired() {
        for (missing in listOf("version_code", "version_name", "url", "sha256", "size")) {
            val fields = good.filter { it.first != missing }.toTypedArray()
            assertFailsWith<UpdateFeedException>("without $missing") { parseUpdateFeed(json(*fields), feedUrl) }
        }
    }

    @Test fun invalidValuesAreRejected() {
        fun with(key: String, value: Any) = json(*good.map { if (it.first == key) key to value else it }.toTypedArray())
        assertFailsWith<UpdateFeedException> { parseUpdateFeed(with("sha256", "abc"), feedUrl) }
        assertFailsWith<UpdateFeedException> { parseUpdateFeed(with("size", 0), feedUrl) }
        assertFailsWith<UpdateFeedException> { parseUpdateFeed(with("version_code", 0), feedUrl) }
        assertFailsWith<UpdateFeedException> { parseUpdateFeed(with("version_name", " "), feedUrl) }
        assertFailsWith<UpdateFeedException>("plain HTTP off loopback") {
            parseUpdateFeed(with("url", "http://viptv.example/viptv.apk"), feedUrl) }
        assertFailsWith<UpdateFeedException> { parseUpdateFeed(with("url", "file:///sdcard/viptv.apk"), feedUrl) }
        assertFailsWith<UpdateFeedException>("userinfo cannot pose as loopback") {
            parseUpdateFeed(with("url", "http://localhost:1@evil.example/x.apk"), feedUrl) }
        assertFailsWith<UpdateFeedException> { parseUpdateFeed(with("url", "http://127.0.0.1.evil.example/x.apk"), feedUrl) }
    }

    @Test fun theChecksumIsNormalisedToLowercase() {
        val feed = parseUpdateFeed(json(*good.map { if (it.first == "sha256") "sha256" to sha.uppercase() else it }.toTypedArray()), feedUrl)
        assertEquals(sha, feed.sha256)
    }

    @Test fun aRelativeUrlResolvesAgainstTheFeed() {
        fun url(value: String) = parseUpdateFeed(json(*good.map { if (it.first == "url") "url" to value else it }.toTypedArray()), feedUrl).url
        assertEquals("https://viptv.example/updates/android/viptv-1301.apk", url("viptv-1301.apk"))
        assertEquals("https://viptv.example/files/viptv.apk", url("/files/viptv.apk"))
    }

    @Test fun loopbackHttpIsAllowedForTheLocalTestFeed() {
        val local = "http://127.0.0.1:8765/update.json"
        val feed = parseUpdateFeed(json(*good.map { if (it.first == "url") "url" to "viptv.apk" else it }.toTypedArray()), local)
        assertEquals("http://127.0.0.1:8765/viptv.apk", feed.url)
    }

    @Test fun theFeedLivesOnTheSignedInServerUnlessTheBuildOverridesIt() {
        val server = "https://viptv.example/updates/android/update.json"
        val own = "https://releases.example/latest/update.json"
        assertEquals(listOf(server), BuildFeeds().withServer("https://viptv.example/").urls)
        assertEquals(listOf(server), BuildFeeds(override = "", builtIn = "").withServer("https://viptv.example").urls)
        assertEquals(listOf(own), BuildFeeds(override = own).withServer("https://viptv.example").urls)
        assertEquals(listOf(own), BuildFeeds(override = own).withServer(null).urls)
        assertEquals(emptyList(), BuildFeeds().withServer(null).urls, "Local mode without a build address has no feed")
    }

    private val arm64Sha = "1a".repeat(32)
    private val v7aSha = "2b".repeat(32)
    private val x86Sha = "3c".repeat(32)
    private val splitSizes = mapOf("arm64-v8a" to 38_000_000L, "armeabi-v7a" to 37_000_000L, "x86_64" to 40_000_000L)

    private fun splitSha(abi: String) = when (abi) {
        "arm64-v8a" -> arm64Sha
        "armeabi-v7a" -> v7aSha
        else -> x86Sha
    }

    private fun apkEntry(abi: String) = "\"$abi\":{\"url\":\"viptv-1301-$abi.apk\",\"sha256\":\"${splitSha(abi)}\",\"size\":${splitSizes[abi]}}"

    private fun rawFeed(apksJson: String) =
        """{"version_code":1301,"version_name":"0.1.301+abc1234","url":"https://viptv.example/updates/android/viptv-1301.apk","sha256":"$sha","size":123456,"apks":$apksJson}"""

    private fun feedWithApks(vararg abis: String = arrayOf("arm64-v8a", "armeabi-v7a", "x86_64")) =
        rawFeed(abis.joinToString(",", "{", "}") { apkEntry(it) })

    private fun chosen(abis: List<String>, feed: String = feedWithApks()): UpdateFeed =
        parseUpdateFeed(feed, feedUrl).forAbis(abis)

    private fun assertUniversal(feed: UpdateFeed) {
        assertEquals("https://viptv.example/updates/android/viptv-1301.apk", feed.url)
        assertEquals(sha, feed.sha256)
        assertEquals(123456, feed.size)
    }

    @Test fun theDevicesFirstSupportedAbiInTheFeedIsChosen() {
        val arm64 = chosen(listOf("arm64-v8a", "armeabi-v7a", "armeabi"))
        assertEquals("https://viptv.example/updates/android/viptv-1301-arm64-v8a.apk", arm64.url)
        assertEquals(arm64Sha, arm64.sha256)
        assertEquals(38_000_000, arm64.size)
        val x86 = chosen(listOf("x86_64", "x86"))
        assertEquals("https://viptv.example/updates/android/viptv-1301-x86_64.apk", x86.url)
        assertEquals(x86Sha, x86.sha256)
    }

    @Test fun aThirtyTwoBitUserlandStaysOnItsThirtyTwoBitAbi() {
        val v7a = chosen(listOf("armeabi-v7a", "armeabi"))
        assertEquals("https://viptv.example/updates/android/viptv-1301-armeabi-v7a.apk", v7a.url)
        assertEquals(v7aSha, v7a.sha256)
    }

    @Test fun theDevicesAbiOrderDecidesNotTheFeeds() {
        val arm64First = feedWithApks("armeabi-v7a", "arm64-v8a")
        assertEquals("https://viptv.example/updates/android/viptv-1301-arm64-v8a.apk", chosen(listOf("arm64-v8a", "armeabi-v7a"), arm64First).url)
        assertEquals("https://viptv.example/updates/android/viptv-1301-armeabi-v7a.apk", chosen(listOf("armeabi-v7a", "arm64-v8a"), arm64First).url)
    }

    @Test fun anAbiTheFeedDoesNotOfferFallsBackToTheUniversalFile() {
        assertUniversal(chosen(listOf("mips", "riscv64")))
        assertUniversal(chosen(emptyList()))
        assertUniversal(chosen(listOf("x86_64"), feedWithApks("arm64-v8a")))
    }

    @Test fun anOldFeedWithoutApksKeepsTheUniversalFile() {
        assertUniversal(parseUpdateFeed(json(*good), feedUrl).forAbis(listOf("arm64-v8a", "armeabi-v7a", "x86_64")))
    }

    @Test fun theUniversalFileIsStillTheFeedsOwnUrlSha256AndSize() {
        val feed = parseUpdateFeed(feedWithApks(), feedUrl)
        assertUniversal(feed)
        assertEquals(setOf("arm64-v8a", "armeabi-v7a", "x86_64"), feed.apks.keys)
        assertEquals("https://viptv.example/updates/android/viptv-1301-arm64-v8a.apk", feed.apks.getValue("arm64-v8a").url)
    }

    @Test fun aMalformedApksMapFallsBackToTheUniversalFile() {
        for (apks in listOf("\"none\"", "[]", "123", "null", "{\"arm64-v8a\":\"viptv.apk\"}")) {
            val feed = parseUpdateFeed(rawFeed(apks), feedUrl)
            assertTrue(feed.apks.isEmpty(), "apks: $apks")
            assertUniversal(feed.forAbis(listOf("arm64-v8a", "armeabi-v7a", "x86_64")))
        }
    }

    @Test fun aBrokenSplitEntryIsDroppedAndTheRestOfTheMapStays() {
        val broken = """{"arm64-v8a":{"url":"http://viptv.example/arm64.apk","sha256":"$arm64Sha","size":10},"armeabi-v7a":{"url":"viptv-1301-armeabi-v7a.apk","sha256":"nothex","size":10},"x86_64":{"url":"viptv-1301-x86_64.apk","sha256":"$x86Sha","size":0}}"""
        val feed = parseUpdateFeed(rawFeed(broken), feedUrl)
        assertTrue(feed.apks.isEmpty(), "every entry is invalid")
        assertUniversal(feed.forAbis(listOf("arm64-v8a", "armeabi-v7a", "x86_64")))
        val partial = """{"arm64-v8a":{"url":"http://viptv.example/arm64.apk","sha256":"$arm64Sha","size":10},${apkEntry("x86_64")}}"""
        val kept = parseUpdateFeed(rawFeed(partial), feedUrl)
        assertEquals(setOf("x86_64"), kept.apks.keys)
        assertUniversal(kept.forAbis(listOf("arm64-v8a")))
        assertEquals("https://viptv.example/updates/android/viptv-1301-x86_64.apk", kept.forAbis(listOf("x86_64")).url)
    }

    @Test fun aSplitUrlResolvesAndItsChecksumIsNormalisedLikeTheUniversals() {
        val only = """{"arm64-v8a":{"url":"https://viptv.example/updates/android/viptv-1301-arm64-v8a.apk","sha256":"${arm64Sha.uppercase()}","size":${splitSizes["arm64-v8a"]}}}"""
        val feed = parseUpdateFeed(rawFeed(only), feedUrl)
        assertEquals(arm64Sha, feed.apks.getValue("arm64-v8a").sha256)
        val relative = """{"arm64-v8a":{"url":"viptv-1301-arm64-v8a.apk","sha256":"$arm64Sha","size":10}}"""
        assertEquals("https://viptv.example/updates/android/viptv-1301-arm64-v8a.apk", parseUpdateFeed(rawFeed(relative), feedUrl).apks.getValue("arm64-v8a").url)
    }

    @Serializable
    private data class CurrentClientFeed(
        @SerialName("version_code") val versionCode: Long,
        @SerialName("version_name") val versionName: String,
        val url: String,
        val sha256: String,
        val size: Long,
        val notes: String? = null,
        @SerialName("min_supported_version_code") val minSupportedVersionCode: Long? = null,
        val kind: String? = null,
    )

    @Test fun theCurrentClientReadsTheNewFeedAsTheUniversalFile() {
        val parsed = Json { ignoreUnknownKeys = true }.decodeFromString(CurrentClientFeed.serializer(), feedWithApks())
        assertEquals(1301, parsed.versionCode)
        assertEquals("https://viptv.example/updates/android/viptv-1301.apk", parsed.url)
        assertEquals(sha, parsed.sha256)
        assertEquals(123456, parsed.size)
    }
}
