package org.viptv.app.downloads

import kotlinx.serialization.Serializable
import org.viptv.app.connection.ServerIdentity

@Serializable
internal data class DownloadOwner(val name: String, val kids: Boolean? = null)

@Serializable
internal data class DownloadShelf(
    val server: ServerIdentity? = null,
    val records: List<DownloadRecord> = emptyList(),
    val progress: List<OfflineProgress> = emptyList(),
    val pendingNext: List<PendingNext> = emptyList(),
    val limited: Map<String, String> = emptyMap(),
    val owners: Map<String, DownloadOwner> = emptyMap(),
    val evicted: Int = 0,
    val evictions: Map<String, Int> = emptyMap(),
) {
    val empty: Boolean get() = records.isEmpty() && progress.isEmpty() && pendingNext.isEmpty()

    fun belongsTo(server: ServerIdentity): Boolean = this.server?.sameServer(server) ?: (server != ServerIdentity.Device)

    fun with(other: DownloadShelf) = DownloadShelf(server ?: other.server, records + other.records,
        (progress + other.progress).sortedBy { it.atMillis }, pendingNext + other.pendingNext, other.limited + limited,
        other.owners + owners, evicted + other.evicted, other.evictions.counting(evictions))

    fun parked(openAddress: String) = copy(server = server?.let { if (it.address == openAddress) it.copy(address = "") else it },
        records = records.map { it.stopped() })

    fun reopened(now: Long) = copy(records = records.map { record -> record.copy(watchedAtMillis = record.watchedAtMillis?.let { now }) })
}

internal fun DownloadBook.opened(server: ServerIdentity, now: Long): DownloadBook {
    val open = DownloadShelf(this.server, records, progress, pendingNext, limited, owners, evicted, evictions)
    val (own, others) = (listOf(open) + parked.map { if (it.belongsTo(server)) it.reopened(now) else it }).partition { it.belongsTo(server) }
    val shelf = own.sortedBy { it.server == null }.reduceOrNull(DownloadShelf::with) ?: DownloadShelf()
    return copy(server = server.copy(id = server.id ?: shelf.server?.id), records = shelf.records, progress = shelf.progress,
        pendingNext = shelf.pendingNext, limited = shelf.limited, owners = shelf.owners, evicted = shelf.evicted, evictions = shelf.evictions,
        parked = others.filterNot { it.empty }.map { it.parked(server.address) })
}

internal fun DownloadBook.knowing(profiles: Map<String, DownloadOwner>): DownloadBook =
    copy(owners = owners + profiles.mapValues { (id, owner) -> owner.copy(kids = owner.kids ?: owners[id]?.kids) })

internal fun Map<String, Int>.counting(more: Map<String, Int>): Map<String, Int> =
    (keys + more.keys).associateWith { (this[it] ?: 0) + (more[it] ?: 0) }

internal fun DownloadRecord.stopped(): DownloadRecord =
    if (state == DownloadState.Resolving || state == DownloadState.Downloading) copy(state = DownloadState.Queued) else this
