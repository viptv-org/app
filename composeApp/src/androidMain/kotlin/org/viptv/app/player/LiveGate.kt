package org.viptv.app.player

internal class LiveGate(private val last: LastLivePicture, private val times: TransportTimes, private val nowMillis: () -> Long,
    private val decided: (LiveJoin) -> Unit) {
    private enum class Phase { Waiting, Matching, Skipping, Settling, Open }

    private var phase = Phase.Waiting
    private val out = ArrayDeque<ByteArray>()
    private var given = 0
    private val held = ArrayList<ByteArray>()
    private val tables = ProgrammeTables()
    private val openedAt = nowMillis()
    private var join = LiveJoin(null, clockRestarted = false)
    private var target = 0L
    private var from = 0L
    private var candidate: Candidate? = null
    private val settled = HashSet<Int>()
    private val shown by lazy { last.shownOnce() }
    private var checked = 0
    private var shift = 0L
    private var same = 0
    private val replayed = TransportPacket()

    val open get() = phase == Phase.Open && out.isEmpty()
    val holds get() = (phase == Phase.Waiting || phase == Phase.Matching) && held.isNotEmpty()
    val skips get() = phase == Phase.Skipping

    fun take(packet: TransportPacket) {
        tables.take(packet)
        when (phase) {
            Phase.Waiting -> { held += packet.copy(); if (times.pictureOrSoundAsBefore()) decide() else if (held.size >= MOST_HELD) giveUp() }
            Phase.Matching -> { held += packet.copy(); match(); if (phase == Phase.Matching && held.size >= MOST_HELD) giveUp() }
            Phase.Skipping -> skip(packet)
            Phase.Settling -> settle(packet)
            Phase.Open -> out += packet.copy()
        }
    }

    fun give(buffer: ByteArray, offset: Int, length: Int): Int {
        val next = out.firstOrNull() ?: return 0
        val count = minOf(length, next.size - given)
        next.copyInto(buffer, offset, given, given + count)
        given += count
        if (given == next.size) { out.removeFirst(); given = 0 }
        return count
    }

    fun adds(rest: ByteArray) { if (rest.isNotEmpty()) out += rest }

    fun giveUp() = release(join.copy(action = LiveJoinAction.NoMatch))

    fun ends() { when (phase) {
        Phase.Waiting, Phase.Matching -> giveUp()
        Phase.Skipping -> decided(join.copy(action = LiveJoinAction.OnlyOld))
        else -> Unit
    } }

    fun tooLate(): Boolean {
        if (phase != Phase.Skipping || nowMillis() - openedAt < LONGEST_SKIP_MS) return false
        last.playsAsItComes = true
        decided(join.copy(action = LiveJoinAction.TooLate))
        return true
    }

    private fun TransportTimes.pictureOrSoundAsBefore() = if (last.pictures) track.pictures else settled

    private fun decide() {
        val first = checkNotNull(times.first)
        join = last.join(first, nowMillis()) ?: return release(join)
        val start = join.startMillis
        when {
            last.playsAsItComes || start != null && start > 0 -> release(join)
            start != null -> skipTo(checkNotNull(last.ticks))
            shown.isEmpty() -> giveUp()
            else -> { phase = Phase.Matching; match() }
        }
    }

    private fun match() {
        val track = times.track
        if (track.units == checked) return
        checked = track.units
        val unit = track.lastUnit
        val before = shown[unit.print] ?: return
        val moved = ticksFrom(before, unit.ticks)
        same = if (moved == shift) same + 1 else 1
        shift = moved
        if (same < SAME_PICTURES) return
        val end = checkNotNull(last.ticks) + shift
        join = join.copy(startMillis = ticksFrom(end, checkNotNull(times.first)) / TICKS_PER_MILLI)
        skipTo(end)
    }

    private fun skipTo(ticks: Long) {
        target = ticks
        phase = Phase.Skipping
        val earlier = held.toList()
        held.clear()
        earlier.forEach { bytes -> replayed.on(bytes, 0).let { if (phase == Phase.Skipping) skip(it) else settle(it) } }
    }

    private fun skip(packet: TransportPacket) {
        val track = times.track
        if (packet.id == track.id && packet.starts) {
            candidate = null
            val ticks = packet.ticks ?: return
            if (ticksFrom(target, ticks) <= 0) return
            if (!track.pictures || packet.marked) return begin(ticks, listOf(packet.copy()))
            candidate = Candidate(ticks, tables.type(packet.id))
        }
        val open = candidate ?: return
        open.take(packet, packet.id == track.id)
        if (open.whole) { candidate = null; begin(open.ticks, open.packets) } else if (open.over) candidate = null
    }

    private fun begin(ticks: Long, packets: List<ByteArray>) {
        from = ticks
        phase = Phase.Settling
        settled += checkNotNull(times.track.id)
        out += tables.packets()
        packets.forEach { settle(replayed.on(it, 0)) }
        decided(join.copy(action = LiveJoinAction.Dropped, droppedMillis = ticksFrom(checkNotNull(times.first), ticks) / TICKS_PER_MILLI,
            missingMillis = ticksFrom(target, ticks) / TICKS_PER_MILLI))
    }

    private fun settle(packet: TransportPacket) {
        if (packet.hasBody && packet.id !in settled && !tables.has(packet.id)) {
            val ticks = packet.ticks
            val current = if (packet.stream == null) packet.starts else ticks != null && ticksFrom(from, ticks) >= 0
            if (!current) return
            settled += packet.id
        }
        out += packet.copy()
        if (ticksFrom(from, times.newest ?: return) >= SETTLING_MS * TICKS_PER_MILLI) phase = Phase.Open
    }

    private fun release(join: LiveJoin) {
        out += held
        held.clear()
        phase = Phase.Open
        decided(join)
    }
}

private class Candidate(val ticks: Long, private val type: Int?) {
    val packets = ArrayList<ByteArray>()
    private var content = ByteArray(0)
    val whole get() = startsAWholePicture(type, content)
    val over get() = content.size >= CANDIDATE_BYTES

    fun take(packet: TransportPacket, picture: Boolean) {
        packets += packet.copy()
        if (picture && packet.hasBody) content += packet.bytes.copyOfRange(packet.media, packet.end)
    }
}

private class ProgrammeTables {
    private val programmes = LinkedHashMap<Int, ArrayList<ByteArray>>().apply { put(0, ArrayList()) }
    private val types = HashMap<Int, Int>()

    fun has(id: Int) = id in programmes
    fun type(id: Int) = types[id]
    fun packets() = programmes.values.flatten()

    fun take(packet: TransportPacket) {
        val kept = programmes[packet.id] ?: return
        if (packet.starts) kept.clear() else if (kept.isEmpty()) return
        kept += packet.copy()
        val content = kept.map { bytes -> TransportPacket().on(bytes, 0).let { it.bytes.copyOfRange(it.body, it.end) } }.reduce(ByteArray::plus)
        val section = content.drop(1 + (content.firstOrNull()?.toInt() ?: return)).map { it.toInt() and 0xFF }
        if (section.size < 3) return
        val end = 3 + (section[1] and 0xF shl 8 or section[2]) - CHECKSUM_BYTES
        if (section.size < end) return
        if (packet.id == 0) for (at in 8 until end - 3 step 4) {
            if (section[at] or section[at + 1] != 0) programmes.getOrPut(section[at + 2] and 0x1F shl 8 or section[at + 3]) { ArrayList() }
        } else if (end > 12) {
            var at = 12 + (section[10] and 0xF shl 8 or section[11])
            while (at + 5 <= end) { types[section[at + 1] and 0x1F shl 8 or section[at + 2]] = section[at]; at += 5 + (section[at + 3] and 0xF shl 8 or section[at + 4]) }
        }
    }
}

internal fun startsAWholePicture(type: Int?, content: ByteArray): Boolean {
    for (at in 0 until content.size - 5) {
        if (content[at].toInt() != 0 || content[at + 1].toInt() != 0 || content[at + 2].toInt() != 1) continue
        val head = content[at + 3].toInt() and 0xFF
        when (type) {
            0x1B -> if (head and 0x1F == 5) return true
            0x24 -> if (head shr 1 and 0x3F in 16..21) return true
            0x01, 0x02 -> if (head == 0 && content[at + 5].toInt() shr 3 and 7 == 1) return true
        }
    }
    return false
}

private const val SAME_PICTURES = 3
private const val MOST_HELD = 32 * 1024 * 1024 / PACKET_BYTES
private const val CANDIDATE_BYTES = 2_048
private const val CHECKSUM_BYTES = 4
private const val LONGEST_SKIP_MS = 25_000L
private const val SETTLING_MS = 3_000L
