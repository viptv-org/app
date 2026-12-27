package org.viptv.app.state

import org.viptv.app.connection.*
import org.viptv.app.downloads.DOWNLOAD_NEEDS_CONVERSION
import org.viptv.app.downloads.DOWNLOAD_ONLY_STREAMS
import org.viptv.app.player.onlyStreams
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SubtitleSnapshot

internal interface DownloadHost {
    val unsupported: String
    suspend fun discoverSources(card: Card, context: RankingContext): List<SourceCandidate>
    suspend fun rank(sources: List<SourceCandidate>, context: RankingContext): RankedSources
    suspend fun admit(source: SourceCandidate): DownloadDelivery
    suspend fun subtitles(card: Card): SubtitleSnapshot
    suspend fun subtitleFile(id: String): ByteArray
}

internal data class ServerDownloads(private val remote: RemoteConnection, private val profile: String) : DownloadHost {
    override val unsupported get() = DOWNLOAD_NEEDS_CONVERSION
    override suspend fun discoverSources(card: Card, context: RankingContext) = remote.sources(card, SourceReuseContext(), context.device).candidates
    override suspend fun rank(sources: List<SourceCandidate>, context: RankingContext) = remote.rankSources(profile, sources, context)
    override suspend fun admit(source: SourceCandidate) = remote.admitDownload(source)
    override suspend fun subtitles(card: Card) = remote.subtitles(card)
    override suspend fun subtitleFile(id: String) = remote.subtitleContent(id).encodeToByteArray()
}

internal data class DeviceDownloads(private val device: LocalConnection, private val profile: String) : DownloadHost {
    override val unsupported get() = DOWNLOAD_ONLY_STREAMS
    override suspend fun discoverSources(card: Card, context: RankingContext) = device.discoverSources(profile, card, context).candidates
    override suspend fun rank(sources: List<SourceCandidate>, context: RankingContext) = device.rankSources(profile, sources, context)
    override suspend fun admit(source: SourceCandidate): DownloadDelivery {
        val opened = device.downloadSource(source.id)
        if (opened.live || opened.onlyStreams()) throw DownloadSourceUnsupported()
        return DownloadDelivery(opened.uri, opened.headers, opened.mimeType, sizeBytes = null)
    }
    override suspend fun subtitles(card: Card) = device.subtitles(profile, card)
    override suspend fun subtitleFile(id: String) = device.subtitleFile(profile, id)
}

internal fun ApplicationController.downloadHost(profile: String): DownloadHost? =
    downloadServer()?.let { ServerDownloads(it, profile) }
        ?: local?.takeIf { downloadEngine?.onDevice() == true }?.let { DeviceDownloads(it, profile) }
