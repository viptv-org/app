package org.viptv.app

internal class FakeBrowserTab : SessionHistory {
    val entries = RecordedList<Int?>().apply { add(null); add(null) }
    var position = 1
    var left = false
    private val moves = ArrayDeque<Int>()
    var popstate: (Int?) -> Unit = {}
    val urls = mutableMapOf<Int, String?>()
    override fun push(index: Int, url: String?) {
        while (entries.size > position + 1) { urls.remove(entries.lastIndex); entries.removeAt(entries.lastIndex) }
        entries += index; position++; urls[position] = url ?: urls[position - 1]
    }
    override fun replace(index: Int, url: String?) { entries[position] = index; if (url != null) urls[position] = url }
    val address get() = urls[position]
    val addresses get() = (1..entries.lastIndex).map { urls[it] }
    override fun go(delta: Int) { moves += delta }
    fun settle() {
        while (moves.isNotEmpty() && !left) {
            val target = position + moves.removeFirst()
            if (target !in entries.indices) continue
            position = target
            if (target == 0) left = true else popstate(entries[target])
        }
    }
    val backEnabled get() = position > 0
    val forwardEnabled get() = position < entries.lastIndex
    fun pressBack() = jump(-1)
    fun jump(delta: Int) { check(position + delta in entries.indices); go(delta); settle() }
    fun pressForward() { check(forwardEnabled); go(1); settle() }
}
