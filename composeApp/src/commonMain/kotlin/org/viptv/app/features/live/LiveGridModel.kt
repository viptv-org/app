package org.viptv.app.features.live

internal const val LiveGridSpan = 150
internal const val LiveGridStep = 30
internal const val LiveGridMinimumBlock = 3

internal sealed interface LiveGridBlock {
    val begin: Int
    val end: Int
    fun covering(begin: Int = this.begin, end: Int = this.end): LiveGridBlock
}

internal data class LiveGridProgramme(val program: LiveProgram, override val begin: Int, override val end: Int) : LiveGridBlock {
    override fun covering(begin: Int, end: Int) = copy(begin = begin, end = end)
}

internal data class LiveGridOpen(override val begin: Int, override val end: Int) : LiveGridBlock {
    override fun covering(begin: Int, end: Int) = copy(begin = begin, end = end)
}

internal data class LiveGridCell(val block: LiveGridBlock, val begin: Int, val end: Int)

internal fun liveGridBlocks(programs: List<LiveProgram>, from: Int, to: Int): List<LiveGridBlock> {
    val blocks = mutableListOf<LiveGridBlock>()
    var cursor = from
    programs.sortedBy { it.start }.forEach { program ->
        val begin = maxOf(program.start, cursor)
        val end = minOf(program.end, to)
        if (end <= begin) return@forEach
        if (begin > cursor) blocks += LiveGridOpen(cursor, begin)
        blocks += LiveGridProgramme(program, begin, end)
        cursor = end
    }
    if (cursor < to) blocks += LiveGridOpen(cursor, to)
    while (blocks.size > 1) {
        val index = blocks.indexOfFirst { it is LiveGridOpen && it.end - it.begin < LiveGridMinimumBlock }
        if (index < 0) break
        val gap = blocks.removeAt(index)
        if (index > 0) blocks[index - 1] = blocks[index - 1].covering(end = gap.end)
        else blocks[0] = blocks[0].covering(begin = gap.begin)
    }
    return blocks
}

internal fun liveGridLimit(rows: List<List<LiveProgram>>): Int {
    val furthest = rows.maxOfOrNull { programs -> programs.maxOfOrNull { it.end } ?: 0 } ?: 0
    return maxOf(LiveGridSpan, (furthest + LiveGridStep - 1) / LiveGridStep * LiveGridStep)
}

internal fun liveGridCells(blocks: List<LiveGridBlock>, window: Int): List<LiveGridCell> {
    val end = window + LiveGridSpan
    val clipped = blocks.mapNotNull { block ->
        val begin = maxOf(block.begin, window)
        val finish = minOf(block.end, end)
        if (finish > begin) LiveGridCell(block, begin, finish) else null
    }
    val kept = clipped.filter { it.end - it.begin >= LiveGridMinimumBlock }.ifEmpty { clipped }
    return kept.mapIndexed { index, cell ->
        cell.copy(begin = if (index == 0) window else cell.begin, end = kept.getOrNull(index + 1)?.begin ?: end)
    }
}

internal data class LiveGridFocus(val row: Int = 0, val minute: Int = 0, val window: Int = 0, val channel: Boolean = false) {
    fun cell(blocks: List<LiveGridBlock>): LiveGridCell? = liveGridCells(blocks, window).let { cells ->
        val at = maxOf(minute, window)
        cells.firstOrNull { at in it.begin until it.end } ?: cells.lastOrNull()
    }

    fun right(blocks: List<LiveGridBlock>, limit: Int): LiveGridFocus {
        if (channel) return copy(channel = false, minute = window)
        val last = maxOf(0, limit - LiveGridSpan)
        val current = cell(blocks)?.block ?: return this
        val next = blocks.getOrNull(blocks.indexOf(current) + 1)
            ?: return if (window < last) copy(window = window + LiveGridStep, minute = maxOf(minute, window + LiveGridStep)) else this
        var moved = window
        while (moved < last && visible(next, moved) < LiveGridMinimumBlock) moved += LiveGridStep
        return copy(window = moved, minute = maxOf(next.begin, moved))
    }

    fun left(blocks: List<LiveGridBlock>): LiveGridFocus {
        if (channel) return this
        val current = cell(blocks)?.block ?: return copy(channel = true)
        val previous = blocks.getOrNull(blocks.indexOf(current) - 1)
            ?: return if (window > 0) copy(window = window - LiveGridStep, minute = window - LiveGridStep) else copy(channel = true)
        var moved = window
        while (moved > 0 && visible(previous, moved) < LiveGridMinimumBlock) moved -= LiveGridStep
        return copy(window = moved, minute = maxOf(previous.begin, moved))
    }

    fun vertical(rows: Int, by: Int): LiveGridFocus = copy(row = (row + by).coerceIn(0, maxOf(0, rows - 1)))

    private fun visible(block: LiveGridBlock, window: Int) = minOf(block.end, window + LiveGridSpan) - maxOf(block.begin, window)
}

internal fun liveGridTop(top: Int, row: Int, visible: Int): Int = when {
    row < top -> row
    row >= top + visible -> row - visible + 1
    else -> top
}

private val liveTitleFlags = listOf("ᴸᶦᵛᵉ" to "LIVE", "ᴺᵉʷ" to "NEW")

internal fun liveProgrammeFlag(title: String, new: Boolean = false): Pair<String, String?> {
    val flag = liveTitleFlags.firstOrNull { (mark, _) -> mark in title } ?: return title.trim() to "NEW".takeIf { new }
    return title.replace(flag.first, "").trim() to flag.second
}

internal fun org.viptv.engine.wire.LiveProgram.toLiveProgram(clock: LiveClock): LiveProgram {
    val (title, flag) = liveProgrammeFlag(title, new)
    return LiveProgram(id, title, clock.minute(start_millis), clock.minute(end_millis), description, flag = flag)
}

internal const val LiveNothingScheduled = "Nothing scheduled"

private val liveEventStamp = Regex("""\(2098-\d{2}-\d{2}""")

internal fun liveEmptyEventSlot(title: String): Boolean = title.isBlank() || liveEventStamp.containsMatchIn(title) || title.trimEnd().endsWith(":")
