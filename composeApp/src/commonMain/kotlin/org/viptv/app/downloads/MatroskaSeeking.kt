package org.viptv.app.downloads

internal class SeekPlace(val timeUs: Long, val offset: Long)

internal enum class SeekReason { ListedCues, NoListedCues, UnusableCues, NoDuration, NoClusters }

internal class MatroskaSeeking(val reason: SeekReason, val clusters: ClusterSeeker? = null)

internal suspend fun matroskaSeeking(ranges: ByteRanges, length: Long): MatroskaSeeking? {
    val window = ByteWindow(ranges)
    val segment = try {
        val head = window.element(0).takeIf { it.id == Matroska.EBML } ?: return null
        window.element(head.end).takeIf { it.id == Matroska.SEGMENT } ?: return null
    } catch (_: Unreadable) { return null }
    val header = MatroskaHeader(window, segment.start, length).apply { read() }
    val first = header.firstCluster ?: return MatroskaSeeking(SeekReason.NoClusters)
    val reason = when {
        header.usableCues && header.durationUs != null -> return MatroskaSeeking(SeekReason.ListedCues)
        header.usableCues -> SeekReason.NoDuration
        header.listedCues != null -> SeekReason.UnusableCues
        else -> SeekReason.NoListedCues
    }
    val clusters = MatroskaClusters(window, length)
    val durationUs = header.durationUs ?: (clusters.lastTicks(first) * header.nanosPerTick / 1_000)
    return MatroskaSeeking(reason, ClusterSeeker(length, first, header.primary, header.nanosPerTick, durationUs))
}

internal class ClusterSeeker(private val length: Long, private val first: Long, private val primary: Long?, private val nanosPerTick: Long, val durationUs: Long) {
    suspend fun before(ranges: ByteRanges, timeUs: Long): SeekPlace {
        val clusters = MatroskaClusters(ByteWindow(ranges), length)
        val target = ticks(timeUs)
        var last: ClusterPlace? = null
        for (reach in KEYFRAME_REACH_US) {
            val start = clusters.nearest(first, minOf(target, last?.ticks ?: target) - ticks(reach))
            val found = clusters.keyframeBefore(start, target, primary)
            found.keyframe?.let { return place(it) }
            last = last ?: found.last
            if (start == first) break
        }
        return last?.let(::place) ?: SeekPlace(0, first)
    }

    private fun place(cluster: ClusterPlace) = SeekPlace(cluster.ticks * nanosPerTick / 1_000, cluster.offset)

    private fun ticks(timeUs: Long) = timeUs * 1_000 / nanosPerTick
}

private const val SEARCH_BYTES = 64 * 1024
private const val NEAR_BYTES = 256L * 1024
private const val BLOCK_HEADER_BYTES = 12
private const val KEYFRAME = 0x80
private const val CLUSTER_START = 0x1F.toByte()
private const val CLUSTER_OPENING_ELEMENTS = 4
private val KEYFRAME_REACH_US = listOf(6_000_000L, 30_000_000L, 120_000_000L)
private val PASSED_OVER = setOf(Matroska.CHAPTERS, Matroska.TAGS, Matroska.ATTACHMENTS, Matroska.VOID, Matroska.CRC)
private val TOP_LEVEL = setOf(Matroska.SEEK_HEAD, Matroska.INFO, Matroska.TRACKS, Matroska.CLUSTER, Matroska.CUES,
    Matroska.CHAPTERS, Matroska.TAGS, Matroska.ATTACHMENTS)

private class MatroskaHeader(private val window: ByteWindow, private val segment: Long, private val length: Long) {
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
        } catch (_: Unreadable) { firstCluster = MatroskaClusters(window, length).next(at + 1, length)?.offset }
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

private class KeyframeSearch(val keyframe: ClusterPlace?, val last: ClusterPlace?)

private class MatroskaClusters(private val window: ByteWindow, private val length: Long) {
    private class Block(val track: Long, val ticks: Long, val keyframe: Boolean)

    suspend fun nearest(first: Long, ticks: Long): Long {
        var low = first
        var high = length
        while (high - low > NEAR_BYTES) {
            val middle = low + (high - low) / 2
            val found = next(middle, high)
            if (found == null || found.ticks > ticks) high = middle else low = found.offset
        }
        return low
    }

    suspend fun next(from: Long, until: Long): ClusterPlace? {
        var at = from
        while (at < until) {
            val bytes = window.upTo(at, SEARCH_BYTES)
            for (index in 0..bytes.size - 4)
                if (bytes[index] == CLUSTER_START && bytes.unsigned(index, 4) == Matroska.CLUSTER) opening(at + index)?.let { return ClusterPlace(it, at + index) }
            if (bytes.size < SEARCH_BYTES) return null
            at += bytes.size - 3
        }
        return null
    }

    suspend fun keyframeBefore(start: Long, target: Long, primary: Long?): KeyframeSearch {
        var keyframe: ClusterPlace? = null
        var last: ClusterPlace? = null
        walk(start, until = { it > target }) { cluster, block ->
            if (last?.offset != cluster) last = ClusterPlace(block.ticks, cluster)
            if (block.keyframe && block.ticks <= target && (primary == null || block.track == primary)) keyframe = ClusterPlace(block.ticks, cluster)
        }
        return KeyframeSearch(keyframe, last)
    }

    suspend fun lastTicks(first: Long): Long {
        var latest = 0L
        var back = SEARCH_BYTES.toLong()
        while (true) {
            val from = maxOf(first, length - back)
            walk(if (from == first) first else next(from, length)?.offset ?: length, until = { false }) { _, block -> latest = maxOf(latest, block.ticks) }
            if (latest > 0 || from == first) return latest
            back *= 4
        }
    }

    private suspend fun opening(at: Long): Long? = try {
        var child = window.element(window.element(at).start)
        repeat(CLUSTER_OPENING_ELEMENTS) { if (child.id == Matroska.CRC || child.id == Matroska.VOID) child = window.element(child.end) }
        child.takeIf { it.id == Matroska.TIMESTAMP && it.size in 1L..8L }?.let { window.at(it.start, (it.end - it.start).toInt()).number() }
    } catch (_: Unreadable) { null }

    private suspend fun walk(start: Long, until: (Long) -> Boolean, block: (cluster: Long, Block) -> Unit) {
        var at = start
        while (at < length) {
            at = try {
                val element = window.element(at)
                if (element.id == Matroska.CLUSTER) {
                    val ticks = opening(at) ?: throw Unreadable()
                    if (until(ticks)) return
                    blocks(at, element, ticks, block)
                } else element.end.takeIf { element.id in TOP_LEVEL + PASSED_OVER && it <= length } ?: throw Unreadable()
            } catch (_: Unreadable) { next(at + 1, length)?.offset ?: return }
        }
    }

    private suspend fun blocks(start: Long, cluster: EbmlElement, base: Long, report: (cluster: Long, Block) -> Unit): Long {
        val end = if (cluster.size == null) null else cluster.end
        var at = cluster.start
        while (at < minOf(end ?: length, length)) {
            val child = window.element(at)
            if (end == null && child.id in TOP_LEVEL) return at
            if (child.id == Matroska.SIMPLE_BLOCK) report(start, header(child, base))
            if (child.id == Matroska.BLOCK_GROUP) grouped(child, base)?.let { report(start, it) }
            at = child.end
        }
        return end ?: at
    }

    private suspend fun grouped(group: EbmlElement, base: Long): Block? {
        var block: Block? = null
        var refers = false
        var at = group.start
        while (at < group.end) {
            val child = window.element(at)
            if (child.id == Matroska.BLOCK) block = header(child, base)
            if (child.id == Matroska.REFERENCE_BLOCK) refers = true
            at = child.end
        }
        return block?.let { Block(it.track, it.ticks, !refers) }
    }

    private suspend fun header(element: EbmlElement, base: Long): Block {
        val bytes = window.upTo(element.start, BLOCK_HEADER_BYTES)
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
