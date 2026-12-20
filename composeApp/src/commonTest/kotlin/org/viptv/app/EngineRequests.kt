package org.viptv.app

import kotlinx.atomicfu.atomic

/**
 * What a MockEngine handler or controller callback saw, recorded on another thread while the test thread reads it.
 *
 * Copy-on-write so an append during a read can never throw ConcurrentModificationException, and every iteration sees
 * the snapshot it started with. Tests read it as a plain List; there is no live view to opt out of.
 */
internal class EngineRequests<T> : AbstractMutableList<T>() {
    private val recorded = atomic(emptyList<T>())

    private inline fun <R> change(edit: (MutableList<T>) -> R): R {
        while (true) {
            val now = recorded.value
            val next = now.toMutableList()
            val result = edit(next)
            if (recorded.compareAndSet(now, next)) return result
        }
    }

    override val size: Int get() = recorded.value.size

    override fun get(index: Int): T = recorded.value[index]

    override fun add(index: Int, element: T) = change { it.add(index, element) }

    override fun add(element: T): Boolean = change { it.add(element) }

    override fun set(index: Int, element: T): T = change { it.set(index, element) }

    override fun removeAt(index: Int): T = change { it.removeAt(index) }

    override fun iterator(): MutableIterator<T> = listIterator(0)

    override fun listIterator(): MutableListIterator<T> = listIterator(0)

    override fun listIterator(index: Int): MutableListIterator<T> = Snapshot(recorded.value, index)

    override fun subList(fromIndex: Int, toIndex: Int): MutableList<T> = recorded.value.subList(fromIndex, toIndex).toMutableList()

    override fun clear() = change { it.clear() }

    override fun removeAll(elements: Collection<T>): Boolean = elements.toSet().let { gone -> change { it.removeAll(gone) } }

    override fun retainAll(elements: Collection<T>): Boolean = elements.toSet().let { kept -> change { it.retainAll(kept) } }

    fun snapshot(): List<T> = recorded.value

    private class Snapshot<T>(private val items: List<T>, private var at: Int) : MutableListIterator<T> {
        override fun hasNext() = at < items.size
        override fun hasPrevious() = at > 0
        override fun next(): T = if (hasNext()) items[at++] else throw NoSuchElementException()
        override fun previous(): T = if (hasPrevious()) items[--at] else throw NoSuchElementException()
        override fun nextIndex() = at
        override fun previousIndex() = at - 1
        override fun remove() = throw UnsupportedOperationException("EngineRequests iterates a snapshot")
        override fun set(element: T) = throw UnsupportedOperationException("EngineRequests iterates a snapshot")
        override fun add(element: T) = throw UnsupportedOperationException("EngineRequests iterates a snapshot")
    }
}
