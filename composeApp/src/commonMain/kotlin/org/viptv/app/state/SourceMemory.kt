package org.viptv.app.state

import androidx.compose.runtime.*
import kotlin.concurrent.Volatile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.ServerIdentity
import org.viptv.app.connection.failsHardFilter
import org.viptv.app.player.TimingOffsets
import org.viptv.app.player.clampOffset
import org.viptv.app.player.clampProviderSubtitleOffset
import org.viptv.app.player.languageCode
import org.viptv.app.player.timingReleaseToken
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate

// Only presentation.source_id is durable; candidate IDs and URLs expire.
@Serializable
internal data class RememberedSource(
    val provider_id: String,
    val languages: List<String> = emptyList(),
    val provider_name: String? = null,
    val source_id: String? = null,
)

@Serializable
internal data class RememberedOffsets(val audio_us: Long = 0, val subtitle_us: Long = 0)

@Serializable
internal data class SourceMemoryRecord(
    val entries: Map<String, RememberedSource> = emptyMap(),
    val across: Set<String> = emptySet(),
    val crossTitle: Map<String, RememberedSource> = emptyMap(),
    val lastManual: Map<String, RememberedSource> = emptyMap(),
    val affinity: Map<String, String> = emptyMap(),
    val offsets: Map<String, RememberedOffsets> = emptyMap(),
    val exactOffsets: Map<String, Long> = emptyMap(),
    val automaticSubtitleTiming: Map<String, Boolean> = emptyMap(),
    val recentChannels: Map<String, List<String>> = emptyMap(),
    val server: ServerIdentity? = null,
)

internal interface SourceMemoryStore {
    fun read(): String?
    fun write(value: String)
}

internal object EmptySourceMemoryStore : SourceMemoryStore {
    override fun read(): String? = null
    override fun write(value: String) = Unit
}

internal enum class MemoryRecord { Sources, Series }

internal expect fun platformSourceMemoryStore(record: MemoryRecord): SourceMemoryStore

internal expect fun sourceMemoryMaxLength(): Int

internal val memoryJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

internal fun decodeSourceMemory(raw: String?): SourceMemoryRecord = raw
    ?.let { runCatching { memoryJson.decodeFromString(SourceMemoryRecord.serializer(), it) }.getOrNull() }
    ?: SourceMemoryRecord()

internal fun encodeSourceMemory(record: SourceMemoryRecord): String =
    memoryJson.encodeToString(SourceMemoryRecord.serializer(), record)

// An episode is remembered as its series, so the next episode inherits the choice.
internal fun rememberedTitle(card: Card): MediaIdentity {
    val parent = card.parent_identity
    return if (card.identity.kind == "series" && parent?.kind == "series") parent else card.identity
}

private val imdbIdPattern = Regex("^tt\\d{1,16}$")

internal fun sourceMemoryKey(profile: String, card: Card): String {
    val title = rememberedTitle(card)
    val imdb = title.id.takeIf(imdbIdPattern::matches)
        ?: (if (card.parent_identity == null) card.identity.ids else emptyList())
            .firstOrNull { it.namespace == "imdb" && imdbIdPattern.matches(it.value) }?.value
        ?: title.ids.firstOrNull { it.namespace == "imdb" && imdbIdPattern.matches(it.value) }?.value
    return "${profileMemoryPrefix(profile)}${title.kind}:${imdb ?: title.id}"
}

internal fun profileMemoryPrefix(profile: String) = "$profile\u001F"

private fun legacySourceMemoryKey(profile: String, card: Card): String {
    val title = rememberedTitle(card)
    return "${profileMemoryPrefix(profile)}${title.kind}:${title.id}"
}

// Tests build their own books; every platform entry point switches this on before it builds a controller.
object SourceMemory {
    @Volatile private var onDevice = false

    private var shared: SourceMemoryBook? = null
    private var sharedSeries: SeriesMemoryBook? = null

    fun useDeviceStorage() { onDevice = true; shared = null; sharedSeries = null }

    internal fun book(): SourceMemoryBook = if (!onDevice) SourceMemoryBook()
        else shared ?: SourceMemoryBook(platformSourceMemoryStore(MemoryRecord.Sources)).also { shared = it }

    internal fun series(): SeriesMemoryBook = if (!onDevice) SeriesMemoryBook()
        else sharedSeries ?: SeriesMemoryBook(platformSourceMemoryStore(MemoryRecord.Series)).also { sharedSeries = it }
}

internal enum class SourceChoice { None, Manual }

internal class SourceMemoryBook(private val store: SourceMemoryStore = EmptySourceMemoryStore) : ProfileMemory {
    private var record by mutableStateOf(decodeSourceMemory(runCatching { store.read() }.getOrNull()))

    var revision: Long = 0
        private set

    fun across(profile: String): Boolean = profile in record.across

    fun setAcross(profile: String, enabled: Boolean) {
        record = record.copy(across = (record.across - profile).let { if (enabled) it + profile else it },
            crossTitle = if (enabled && profile !in record.crossTitle) record.lastManual[profile]?.let { record.crossTitle + (profile to it) } ?: record.crossTitle else record.crossTitle)
        persist()
    }

    fun context(profile: String, card: Card): org.viptv.app.connection.SourceReuseContext =
        org.viptv.app.connection.SourceReuseContext(entry(profile, card)?.wire(),
            record.crossTitle[profile]?.takeIf { across(profile) }?.wire())

    fun choice(profile: String, card: Card): RememberedSource? = entry(profile, card)
        ?: record.crossTitle[profile]?.takeIf { across(profile) }

    private fun persist() {
        revision++
        val (trimmed, encoded) = trimToLength(record, sourceMemoryMaxLength(), ::encodeSourceMemory, SourceMemoryRecord::withoutOldest)
        record = trimmed
        runCatching { store.write(encoded) }
    }

    fun entry(profile: String, card: Card): RememberedSource? =
        record.entries[sourceMemoryKey(profile, card)] ?: record.entries[legacySourceMemoryKey(profile, card)]

    fun remember(profile: String, card: Card, source: SourceCandidate, manual: Boolean = true) {
        if (!source.provider_id.durableSourceText()) return
        val key = sourceMemoryKey(profile, card)
        val legacyKey = legacySourceMemoryKey(profile, card)
        val remembered = RememberedSource(source.provider_id,
            source.audio_languages.map(String::trim).filter { it.isNotEmpty() && languageCode(it) != null }.distinct().take(MAX_LANGUAGES),
            source.presentation?.provider_name?.takeIf { it.durableSourceText() }, source.presentation?.source_id?.takeIf { it.durableSourceText() })
        val entries = (record.entries - key - legacyKey + (key to remembered)).keepNewest(MAX_ENTRIES)
        record = record.copy(
            entries = entries,
            lastManual = if (manual) record.lastManual + (profile to remembered) else record.lastManual,
            crossTitle = if (manual && across(profile)) record.crossTitle + (profile to remembered) else record.crossTitle,
        )
        persist()
    }

    // One provider per profile: the last start that reached a presented frame, manual or automatic.
    fun affinity(profile: String): String? = record.affinity[profile]

    fun recentChannels(profile: String): List<String> = record.recentChannels[profile].orEmpty()

    fun rememberChannel(profile: String, channel: String) {
        val recent = (listOf(channel) + recentChannels(profile).filterNot { it == channel }).take(LiveRecentLimit)
        if (recent == recentChannels(profile)) return
        record = record.copy(recentChannels = record.recentChannels + (profile to recent))
        persist()
    }

    fun forgetChannel(profile: String, channel: String) {
        val recent = recentChannels(profile).filterNot { it == channel }
        if (recent == recentChannels(profile)) return
        record = record.copy(recentChannels = record.recentChannels + (profile to recent))
        persist()
    }

    fun rememberAffinity(profile: String, providerId: String) {
        val provider = providerId.trim().takeIf { it.isNotEmpty() && it.length <= MAX_AFFINITY_LENGTH && it.none(Char::isISOControl) }
            ?: return
        if (record.affinity[profile] == provider) return
        record = record.copy(affinity = (record.affinity - profile + (profile to provider)).keepNewest(MAX_PROFILES))
        persist()
    }

    fun offsets(profile: String, source: SourceCandidate): TimingOffsets =
        releaseKey(profile, source)?.let(record.offsets::get)?.let { TimingOffsets(it.audio_us, it.subtitle_us) } ?: TimingOffsets()

    fun rememberOffsets(profile: String, source: SourceCandidate, value: TimingOffsets) {
        val key = releaseKey(profile, source) ?: return
        val remembered = RememberedOffsets(clampOffset(value.audioUs), clampOffset(value.subtitleUs))
        if (record.offsets[key] == remembered.takeUnless { it == RememberedOffsets() }) return
        val merged = record.offsets - key + if (remembered == RememberedOffsets()) emptyMap() else mapOf(key to remembered)
        record = record.copy(offsets = merged.keepNewest(MAX_OFFSETS))
        persist()
    }

    fun automaticSubtitleTiming(profile: String): Boolean? = record.automaticSubtitleTiming[profile]

    fun setAutomaticSubtitleTiming(profile: String, enabled: Boolean) {
        if (automaticSubtitleTiming(profile) == enabled) return
        record = record.copy(automaticSubtitleTiming = (record.automaticSubtitleTiming - profile + (profile to enabled)).keepNewest(MAX_PROFILES))
        persist()
    }

    fun timingOffset(release: String, audio: String, subtitle: String?): Long? =
        exactOffsetKey(release, audio, subtitle)?.let(record.exactOffsets::get)

    fun rememberTimingOffset(release: String, audio: String, subtitle: String?, offset: Long?) {
        val key = exactOffsetKey(release, audio, subtitle) ?: return
        if (record.exactOffsets[key] == offset) return
        val next = record.exactOffsets - key + if (offset == null) emptyMap() else
            mapOf(key to if (subtitle != null) clampProviderSubtitleOffset(offset) else clampOffset(offset))
        record = record.copy(exactOffsets = next.keepNewest(MAX_OFFSETS))
        persist()
    }

    override fun forgetProfile(profile: String) {
        val prefix = profileMemoryPrefix(profile)
        val next = record.copy(
            entries = record.entries.filterKeys { !it.startsWith(prefix) },
            across = record.across - profile,
            crossTitle = record.crossTitle - profile,
            lastManual = record.lastManual - profile,
            affinity = record.affinity - profile,
            offsets = record.offsets.filterKeys { !it.startsWith(prefix) },
            exactOffsets = record.exactOffsets.filterKeys { !it.startsWith(prefix) },
            automaticSubtitleTiming = record.automaticSubtitleTiming - profile,
            recentChannels = record.recentChannels - profile,
        )
        if (next == record) return
        record = next
        persist()
    }

    override fun clear() {
        val emptied = SourceMemoryRecord(server = record.server)
        if (record == emptied) return
        record = emptied
        persist()
    }

    fun belongsTo(server: ServerIdentity): Boolean = record.server?.sameServer(server) != false

    fun open(server: ServerIdentity) {
        val named = server.copy(id = server.id ?: record.server?.id?.takeIf { belongsTo(server) })
        if (record.server == named) return
        record = record.copy(server = named)
        persist()
    }

    fun forget(profile: String, card: Card) {
        val key = sourceMemoryKey(profile, card)
        val legacyKey = legacySourceMemoryKey(profile, card)
        if (key !in record.entries && legacyKey !in record.entries) return
        record = record.copy(entries = record.entries - key - legacyKey)
        persist()
    }

    companion object {
        const val MAX_OFFSETS = 48
        const val MAX_ENTRIES = 200
        const val MAX_LANGUAGES = 8
        const val MAX_PROFILES = 16
        const val MAX_AFFINITY_LENGTH = 128
    }
}

private fun SourceMemoryRecord.withoutOldest(): SourceMemoryRecord? = when {
    entries.isNotEmpty() -> copy(entries = entries.withoutOldest()!!)
    exactOffsets.isNotEmpty() -> copy(exactOffsets = exactOffsets.withoutOldest()!!)
    automaticSubtitleTiming.isNotEmpty() -> copy(automaticSubtitleTiming = automaticSubtitleTiming.withoutOldest()!!)
    offsets.isNotEmpty() -> copy(offsets = offsets.withoutOldest()!!)
    lastManual.isNotEmpty() -> copy(lastManual = lastManual.withoutOldest()!!)
    crossTitle.isNotEmpty() -> copy(crossTitle = crossTitle.withoutOldest()!!)
    recentChannels.isNotEmpty() -> copy(recentChannels = recentChannels.withoutOldest()!!)
    affinity.isNotEmpty() -> copy(affinity = affinity.withoutOldest()!!)
    across.isNotEmpty() -> copy(across = across.drop(1).toSet())
    else -> null
}

internal fun SourceCandidate.matchesPreferred(memory: RememberedSource): Boolean =
    provider_id == memory.provider_id &&
        (memory.source_id == null || presentation?.source_id == memory.source_id) &&
        (memory.source_id != null || memory.provider_name == null || presentation?.provider_name.equals(memory.provider_name, ignoreCase = true))

// The remembered add-on/supplier wins, then the same add-on, then any other row in the remembered audio; a row with no matching audio is never a substitute.
internal fun RankedSources.matchingSource(memory: RememberedSource): SourceCandidate? {
    val eligible = rows.filterNot { it.failsHardFilter() }
    val preferred = eligible.filter { it.matchesPreferred(memory) }
    val sameProvider = eligible.filter { it.provider_id == memory.provider_id }
    val wanted = memory.languages.mapNotNull(::languageCode).toSet()
    return preferred.firstOrNull { it.speaks(wanted) }
        ?: sameProvider.firstOrNull { it.speaks(wanted) }
        ?: eligible.firstOrNull { it.speaks(wanted) }
        ?: if (wanted.isEmpty()) preferred.firstOrNull() ?: sameProvider.firstOrNull() else null
}

private fun SourceCandidate.speaks(wanted: Set<String>): Boolean =
    wanted.isNotEmpty() && audio_languages.any { languageCode(it) in wanted }

internal val rememberedKinds = setOf("movie", "series")

internal fun PreferencesSnapshot?.rememberedSourceReuseEnabled(): Boolean =
    this?.preferences?.remembered_source_reuse != false

internal fun ApplicationController.rememberProviderAffinity(profile: String) {
    val provider = mutable.value.playingSource?.provider_id ?: return
    sourceMemory.rememberAffinity(profile, provider)
}

internal fun ApplicationController.rememberSourceChoice() {
    val choice = sourceChoice
    sourceChoice = SourceChoice.None
    if (!mutable.value.preferences.rememberedSourceReuseEnabled()) return
    val profile = mutable.value.selectedProfile ?: return
    val card = mutable.value.sourceTitle ?: return
    val source = mutable.value.playingSource ?: return
    if (card.identity.kind !in rememberedKinds) return
    val manual = choice == SourceChoice.Manual
    if (!manual && sourceMemory.entry(profile, card) != null) return
    // Only stamp a probed audio language onto sources that declare audio languages;
    // unmarked/multi suppliers (like VidLink) must stay unmarked so preferred-source reuse never self-rejects them on re-entry.
    val declaredAudio = source.audio_languages.isNotEmpty()
    val language = if (declaredAudio) mutable.value.playback?.selectedAudioLanguage?.takeIf { languageCode(it) != null } else null
    sourceMemory.remember(profile, card, source.copy(audio_languages = language?.let(::listOf)
        ?: source.audio_languages.takeIf { it.size == 1 }.orEmpty()), manual = manual)
}

internal fun RememberedSource.wire() = org.viptv.app.connection.SourceReuseMemory(provider_id, languages, provider_name, source_id)

internal fun releaseKey(profile: String, source: SourceCandidate): String? {
    if (profile.isEmpty()) return null
    val binge = source.binge_group?.takeIf { it.durableSourceText() }
    val provider = source.provider_id.takeIf { it.durableSourceText() }
    val fingerprint = source.source_fingerprint?.takeIf { it.durableSourceText() }
    return when {
        binge != null && provider != null -> "$profile\u001Fbinge\u001F$provider\u001F$binge"
        fingerprint != null -> "$profile\u001Ffile\u001F$fingerprint"
        else -> null
    }
}

private fun String.durableSourceText(): Boolean = isNotBlank() && length <= 256 && !contains("://") && none { it.isISOControl() }

internal fun SourceCandidate.stableTimingSource(authorizedRelease: String?, allowProviderFingerprint: Boolean): String? {
    authorizedRelease.timingReleaseToken()?.let { return "authorized:$it" }
    // Older torrent fingerprints do not prove which member file was resolved.
    if (!allowProviderFingerprint || delivery != "direct") return null
    val fingerprint = source_fingerprint.timingReleaseToken() ?: return null
    // Classic add-on HTTP fingerprints omit the URL and can collide across edits.
    return when {
        provider_id.startsWith("vsources:") -> "vsources:$fingerprint"
        else -> null
    }
}

internal fun Card.timingMediaIdentity(): MediaIdentity =
    identity.copy(edition = identity.edition ?: parent_identity?.edition)

internal fun exactTimingRelease(profile: String, card: Card, source: SourceCandidate, authorizedRelease: String? = null): String? =
    source.stableTimingSource(authorizedRelease, allowProviderFingerprint = true)?.let { exactTimingReleaseKey(profile, card, it) }

internal fun exactTimingReleaseKey(profile: String, card: Card, release: String): String? {
    val identity = card.timingMediaIdentity()
    val media = listOf(identity.kind, card.provider_id, identity.id).takeIf { it.all(String::durableSourceText) } ?: return null
    val edition = identity.edition?.let { it.takeIf(String::durableSourceText) ?: return null }.orEmpty()
    val episode = identity.episode?.let {
        if (!it.order.durableSourceText()) return null
        listOf(it.order, it.season.toString(), it.episode.toString())
    } ?: listOf("", "", "")
    return profileMemoryPrefix(profile) + (listOf("timing-v2") + media + edition + episode + release).joinToString("\u001F")
}

private fun exactOffsetKey(release: String, audio: String, subtitle: String?): String? {
    if (!audio.startsWith("exact:") || subtitle?.startsWith("exact:") == false) return null
    return listOfNotNull(release, audio, subtitle).joinToString("\u001F")
}
