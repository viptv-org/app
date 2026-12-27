package org.viptv.app.downloads

import org.viptv.app.player.INDEX_PAST_MILLIS

internal class SeekPlace(val timeUs: Long, val offset: Long)

internal enum class SeekReason { ListedCues, NoListedCues, UnusableCues, NoDuration, NoClusters }

internal class MatroskaSeeking(val reason: SeekReason, private val seeker: ClusterSeeker? = null, val declaredUs: Long? = null) {
    val clusters: ClusterSeeker? get() = seeker.takeIf { reason != SeekReason.ListedCues }

    suspend fun after(ranges: ByteRanges, offset: Long): SeekPlace? = seeker?.after(ranges, offset)
}

internal const val LOOKUP_BYTES = 128L shl 20

internal suspend fun matroskaSeeking(ranges: ByteRanges, length: Long, readLimit: Long = LOOKUP_BYTES): MatroskaSeeking? {
    val limited = ranges.limited(readLimit)
    val window = ByteWindow(limited)
    val segment = try {
        val head = window.element(0).takeIf { it.id == Matroska.EBML } ?: return null
        window.element(head.end).takeIf { it.id == Matroska.SEGMENT } ?: return null
    } catch (_: Unreadable) { return null }
    val clusters = MatroskaClusters(limited, length)
    val header = MatroskaHeader(window, segment.start, length, clusters)
    try { header.read() } catch (_: ReadLimit) { }
    val first = header.firstCluster ?: return MatroskaSeeking(SeekReason.NoClusters)
    val reason = when {
        header.usableCues && header.durationUs != null -> SeekReason.ListedCues
        header.usableCues -> SeekReason.NoDuration
        header.listedCues != null -> SeekReason.UnusableCues
        else -> SeekReason.NoListedCues
    }
    val durationUs = header.durationUs ?: try { clusters.lastTicks(first)?.let { it * header.nanosPerTick / 1_000 } } catch (_: ReadLimit) { null }
    return MatroskaSeeking(reason, ClusterSeeker(length, first, header.primary, header.nanosPerTick, durationUs), header.durationUs)
}

internal class ClusterSeeker(private val length: Long, val first: Long, private val primary: Long?, private val nanosPerTick: Long, val durationUs: Long?) {
    private val latest = durationUs?.let { ticks(it + PAST_THE_LENGTH_US) } ?: Long.MAX_VALUE

    suspend fun reachingTheLastBlock(ranges: ByteRanges, readLimit: Long): ClusterSeeker {
        val listed = durationUs ?: return this
        val last = try { MatroskaClusters(ranges.limited(readLimit), length).lastTicks(first) } catch (_: ReadLimit) { null } ?: return this
        val endUs = last * nanosPerTick / 1_000
        return if (endUs > listed + INDEX_PAST_MILLIS * 1_000) ClusterSeeker(length, first, primary, nanosPerTick, endUs) else this
    }

    suspend fun after(ranges: ByteRanges, offset: Long): SeekPlace? =
        MatroskaClusters(ranges, length, latest).next(maxOf(offset, first), length)?.let { SeekPlace(it.ticks * nanosPerTick / 1_000, it.offset) }

    suspend fun before(ranges: ByteRanges, timeUs: Long, readLimit: Long = LOOKUP_BYTES): SeekPlace {
        val clusters = MatroskaClusters(ranges.limited(readLimit), length, latest)
        val target = ticks(timeUs)
        val search = KeyframeSearch(target, primary, ClusterPlace(0, first))
        try {
            for (reach in KEYFRAME_REACH_US) {
                val end = if (search.last.offset == first) target else minOf(target, search.last.ticks)
                val start = clusters.nearest(first, end - ticks(reach), search::passed)
                clusters.keyframes(start, search)
                if (search.keyframe != null || start.offset == first) break
            }
        } catch (_: ReadLimit) { }
        val found = search.keyframe ?: search.last
        return SeekPlace(found.ticks * nanosPerTick / 1_000, found.offset)
    }

    private fun ticks(timeUs: Long) = timeUs * 1_000 / nanosPerTick
}

private const val SCAN_BYTES = 64 * 1024
private const val ELEMENT_BYTES = 16 * 1024
private const val NEAR_BYTES = 256L * 1024
private const val HOPS = 8
private const val BLOCK_HEADER_BYTES = 12
private const val KEYFRAME = 0x80
private const val CLUSTER_START = 0x1F.toByte()
private const val CLUSTER_OPENING_ELEMENTS = 4
private const val CLUSTER_CONTENT_ELEMENTS = 4
private const val PAST_THE_LENGTH_US = 600_000_000L
private val KEYFRAME_REACH_US = listOf(6_000_000L, 30_000_000L, 120_000_000L)
private val PASSED_OVER = setOf(Matroska.CHAPTERS, Matroska.TAGS, Matroska.ATTACHMENTS, Matroska.VOID, Matroska.CRC)
private val TOP_LEVEL = setOf(Matroska.SEEK_HEAD, Matroska.INFO, Matroska.TRACKS, Matroska.CLUSTER, Matroska.CUES,
    Matroska.CHAPTERS, Matroska.TAGS, Matroska.ATTACHMENTS)
private val BESIDE_CLUSTERS = TOP_LEVEL + PASSED_OVER
private val CLUSTER_CONTENT = setOf(Matroska.SIMPLE_BLOCK, Matroska.BLOCK_GROUP, Matroska.ENCRYPTED_BLOCK, Matroska.POSITION,
    Matroska.PREVIOUS_SIZE, Matroska.SILENT_TRACKS, Matroska.VOID, Matroska.CRC)

internal class ReadLimit : Exception()

private fun ByteRanges.limited(bytes: Long): ByteRanges {
    var left = bytes
    return ByteRanges { offset, count ->
        if (left <= 0) throw ReadLimit()
        read(offset, count).also { left -= it.size }
    }
}

private class MatroskaHeader(private val window: ByteWindow, private val segment: Long, private val length: Long, private val clusters: MatroskaClusters) {
    var firstCluster: Long? = null
        private set
    var listedCues: Long? = null
        private set
    var nanosPerTick = 1_000_000L
        private set
    var primary: Long? = null
        private set
    var usableCues = false
        private set
    private var durationTicks: Double? = null
    val durationUs: Long? get() = durationTicks?.let { (it * nanosPerTick / 1_000).toLong() }

    suspend fun read() {
        var at = segment
        try {
            while (at < length) {
                val element = window.element(at)
                when (element.id) {
                    Matroska.SEEK_HEAD -> listedCues = listedCues ?: listedPosition(window.children(element), Matroska.CUES)?.let { segment + it }
                    Matroska.INFO -> info(window.children(element).toMap())
                    Matroska.TRACKS -> primary = primaryTrack(window.children(element))
                    Matroska.CUES -> usableCues = usable(element)
                    Matroska.CLUSTER -> { firstCluster = at; break }
                    !in PASSED_OVER -> throw Unreadable()
                }
                at = element.end
            }
        } catch (_: Unreadable) { firstCluster = clusters.next(at + 1, length)?.offset }
        if (!usableCues) usableCues = try { listedCues?.let { window.element(it) }?.let { usable(it) } == true } catch (_: Unreadable) { false }
    }

    private fun info(fields: Map<Long, ByteArray>) {
        fields[Matroska.TIMESTAMP_SCALE]?.number()?.takeIf { it > 0 }?.let { nanosPerTick = it }
        durationTicks = fields[Matroska.DURATION]?.decimal()?.takeIf { it > 0 }
    }

    private suspend fun usable(cues: EbmlElement): Boolean = cues.id == Matroska.CUES && cues.end <= length &&
        window.children(cues).filter { it.first == Matroska.CUE_POINT }.any { point ->
            ebmlChildren(point.second).filter { it.first == Matroska.CUE_TRACK_POSITIONS }
                .any { primary == null || ebmlChildren(it.second).toMap()[Matroska.CUE_TRACK]?.number() == primary }
        }
}

private class ClusterPlace(val ticks: Long, val offset: Long)

private class Block(val track: Long, val ticks: Long, val keyframe: Boolean)

private class KeyframeSearch(val target: Long, private val primary: Long?, first: ClusterPlace) {
    var keyframe: ClusterPlace? = null
        private set
    var last = first
        private set

    fun passed(cluster: ClusterPlace) { if (cluster.ticks in last.ticks..target) last = cluster }

    fun saw(cluster: ClusterPlace, block: Block) {
        passed(cluster)
        if (block.keyframe && block.ticks <= target && (primary == null || block.track == primary)) keyframe = ClusterPlace(block.ticks, cluster.offset)
    }
}

private class MatroskaClusters(ranges: ByteRanges, private val length: Long, private val latest: Long = Long.MAX_VALUE) {
    private val scanned = ByteWindow(ranges, SCAN_BYTES)
    private val elements = ByteWindow(ranges, ELEMENT_BYTES)

    suspend fun nearest(first: Long, ticks: Long, passed: (ClusterPlace) -> Unit): ClusterPlace {
        var low = ClusterPlace(0, first)
        var high = length
        var highest = latest
        var byTime = true
        while (low.ticks < ticks && high - low.offset > NEAR_BYTES) {
            val share = if (byTime && highest < Long.MAX_VALUE) (ticks - low.ticks).toDouble() / (highest - low.ticks).coerceAtLeast(1) else 0.5
            byTime = !byTime
            val probe = low.offset + 1 + ((high - low.offset) * share.coerceIn(0.0, 0.95)).toLong()
            val found = next(probe, high, low.ticks..highest)
            if (found == null || found.ticks > ticks) {
                high = probe
                found?.let { highest = it.ticks }
                continue
            }
            low = found.also(passed)
            for (hop in 1..HOPS) {
                val following = following(low) ?: break
                if (following.ticks > ticks) return low
                low = following.also(passed)
            }
        }
        return low
    }

    suspend fun next(from: Long, until: Long, within: LongRange = 0..latest): ClusterPlace? {
        var at = from
        while (at < until) {
            val bytes = scanned.upTo(at, SCAN_BYTES)
            for (index in 0..bytes.size - 4)
                if (bytes[index] == CLUSTER_START && bytes.unsigned(index, 4) == Matroska.CLUSTER) opening(at + index)?.takeIf { it.ticks in within }?.let { return it }
            if (bytes.size < SCAN_BYTES) return null
            at += bytes.size - 3
        }
        return null
    }

    suspend fun keyframes(start: ClusterPlace, search: KeyframeSearch) = walk(start.offset, until = { it > search.target }, search::saw)

    suspend fun lastTicks(first: Long): Long? {
        var latest = 0L
        var back = SCAN_BYTES.toLong()
        while (true) {
            val from = maxOf(first, length - back)
            walk(if (from == first) first else next(from, length)?.offset ?: length, until = { false }) { _, block -> latest = maxOf(latest, block.ticks) }
            if (latest > 0 || from == first) return latest.takeIf { it > 0 }
            back *= 4
        }
    }

    private suspend fun following(cluster: ClusterPlace): ClusterPlace? = try {
        opening(elements.element(cluster.offset).end)?.takeIf { it.ticks in cluster.ticks..latest }
    } catch (_: Unreadable) { null }

    private suspend fun opening(at: Long): ClusterPlace? = try {
        val cluster = elements.element(at)
        var child = elements.element(cluster.start)
        repeat(CLUSTER_OPENING_ELEMENTS) { if (child.id == Matroska.CRC || child.id == Matroska.VOID) child = elements.element(child.end) }
        if (cluster.id != Matroska.CLUSTER || child.id != Matroska.TIMESTAMP || child.size !in 1L..8L) throw Unreadable()
        val ticks = elements.at(child.start, (child.end - child.start).toInt()).number()
        ClusterPlace(ticks, at).takeIf { ticks >= 0 && holdsContent(cluster, child.end) && isFollowed(cluster) }
    } catch (_: Unreadable) { null }

    private suspend fun holdsContent(cluster: EbmlElement, at: Long): Boolean {
        val end = if (cluster.size == null) Long.MAX_VALUE else cluster.end
        var next = at
        repeat(CLUSTER_CONTENT_ELEMENTS) {
            if (next == end || next >= length) return true
            val content = elements.element(next)
            if (cluster.size == null && content.id in TOP_LEVEL) return true
            if (content.id !in CLUSTER_CONTENT || content.end > end) return false
            next = content.end
        }
        return true
    }

    private suspend fun isFollowed(cluster: EbmlElement): Boolean =
        cluster.size == null || cluster.end >= length || elements.element(cluster.end).id in BESIDE_CLUSTERS

    private suspend fun walk(start: Long, until: (Long) -> Boolean, block: (ClusterPlace, Block) -> Unit) {
        var at = start
        var reached = 0L
        while (at < length) {
            at = try {
                val element = elements.element(at)
                if (element.id == Matroska.CLUSTER) {
                    val cluster = opening(at) ?: throw Unreadable()
                    if (until(cluster.ticks)) return
                    reached = maxOf(reached, cluster.ticks)
                    blocks(cluster, element, block)
                } else element.end.takeIf { element.id in BESIDE_CLUSTERS && it <= length } ?: throw Unreadable()
            } catch (_: Unreadable) { next(at + 1, length, reached..latest)?.offset ?: return }
        }
    }

    private suspend fun blocks(place: ClusterPlace, cluster: EbmlElement, report: (ClusterPlace, Block) -> Unit): Long {
        val end = if (cluster.size == null) null else cluster.end
        var at = cluster.start
        while (at < minOf(end ?: length, length)) {
            val child = elements.element(at)
            if (end == null && child.id in TOP_LEVEL) return at
            if (child.id == Matroska.SIMPLE_BLOCK) report(place, header(child, place.ticks))
            if (child.id == Matroska.BLOCK_GROUP) grouped(child, place.ticks)?.let { report(place, it) }
            at = child.end
        }
        return end ?: at
    }

    private suspend fun grouped(group: EbmlElement, base: Long): Block? {
        var block: Block? = null
        var refers = false
        var at = group.start
        while (at < group.end) {
            val child = elements.element(at)
            if (child.id == Matroska.BLOCK) block = header(child, base)
            if (child.id == Matroska.REFERENCE_BLOCK) refers = true
            at = child.end
        }
        return block?.let { Block(it.track, it.ticks, !refers) }
    }

    private suspend fun header(element: EbmlElement, base: Long): Block {
        val bytes = elements.upTo(element.start, BLOCK_HEADER_BYTES)
        val number = vintLength(bytes, 0, 8)
        if (bytes.size < number + 3) throw Unreadable()
        val track = bytes.unsigned(0, number) and ((1L shl (7 * number)) - 1)
        return Block(track, base + bytes.unsigned(number, 2).toShort(), bytes[number + 2].toInt() and KEYFRAME != 0)
    }
}

private fun primaryTrack(entries: List<Pair<Long, ByteArray>>): Long? {
    val tracks = entries.filter { it.first == Matroska.TRACK_ENTRY }.map { ebmlChildren(it.second).toMap() }
    return listOf(1L, 2L).firstNotNullOfOrNull { type ->
        val typed = tracks.filter { it[Matroska.TRACK_TYPE]?.number() == type }
        typed.lastOrNull { it[Matroska.TRACK_DEFAULT]?.number() != 0L } ?: typed.firstOrNull()
    }?.get(Matroska.TRACK_NUMBER)?.number()
}

private fun ByteArray.decimal(): Double? = when (size) {
    4 -> Float.fromBits(unsigned(0, 4).toInt()).toDouble()
    8 -> Double.fromBits(unsigned(0, 8))
    else -> null
}
