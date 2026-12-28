/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.platform

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * A list with the semantics of java.util.concurrent.CopyOnWriteArrayList for the platforms that do not have it
 * (JS, wasm, native): every mutation replaces the backing array, and iterators walk the snapshot taken when they were
 * created. A listener may therefore add or remove listeners (a weak listener whose referent was collected removes
 * itself) while the list is being iterated, without a ConcurrentModificationException. As in Java, the iterators do
 * not support mutation, and several threads may change the list at once: on native, the views of a data frame made in
 * parallel ([org.molap.dataframe.mapInParallel]) all listen to it.
 *
 * @author Luc Girardin
 */
@OptIn(ExperimentalAtomicApi::class)
internal class CopyOnWriteList<T> : AbstractMutableList<T>() {
    private val snapshot = AtomicReference(EMPTY)
    private val items: Array<Any?> get() = snapshot.load()

    /**
     * Replaces the array by what [change] makes of it, again when another thread replaced it meanwhile, and returns the one
     * it was made of. Nothing changes when it gives the same one.
     */
    private inline fun replace(change: (Array<Any?>) -> Array<Any?>): Array<Any?> {
        while (true) {
            val current = snapshot.load()
            val changed = change(current)
            if (changed === current || snapshot.compareAndSet(current, changed)) return current
        }
    }

    /** As [replace]; whether anything changed. */
    private inline fun change(change: (Array<Any?>) -> Array<Any?>): Boolean {
        var isChanged = false
        replace { current -> change(current).also { isChanged = it !== current } }
        return isChanged
    }

    override val size: Int
        get() = items.size

    @Suppress("UNCHECKED_CAST")
    override fun get(index: Int): T {
        val current = items
        checkIndex(index, current.size)
        return current[index] as T
    }

    @Suppress("UNCHECKED_CAST")
    override fun set(index: Int, element: T): T = replace { current ->
        checkIndex(index, current.size)
        current.copyOf().also { it[index] = element }
    }[index] as T

    /** At the end, whatever the threads add at once: the inherited one adds at the size read before. */
    override fun add(element: T): Boolean = change { it.inserting(it.size, arrayOf(element)) }

    override fun add(index: Int, element: T) {
        replace { it.inserting(index, arrayOf(element)) }
    }

    @Suppress("UNCHECKED_CAST")
    override fun removeAt(index: Int): T = replace { current ->
        checkIndex(index, current.size)
        current.without(index)
    }[index] as T

    // The inherited implementations of these go through iterator().remove(), which the snapshot iterators do not support
    override fun remove(element: T): Boolean = change { current ->
        val index = current.indexOf(element)
        if (index < 0) current else current.without(index)
    }

    override fun removeAll(elements: Collection<T>): Boolean = retain { it !in elements }

    override fun retainAll(elements: Collection<T>): Boolean = retain { it in elements }

    override fun addAll(elements: Collection<T>): Boolean = change { it.inserting(it.size, elements.toTypedArray<Any?>()) }

    override fun addAll(index: Int, elements: Collection<T>): Boolean = change { it.inserting(index, elements.toTypedArray<Any?>()) }

    @Suppress("UNCHECKED_CAST")
    private inline fun retain(keep: (T) -> Boolean): Boolean = change { current ->
        val kept = current.filter { keep(it as T) }
        if (kept.size == current.size) current else kept.toTypedArray()
    }

    override fun clear() {
        snapshot.store(EMPTY)
    }

    private fun Array<Any?>.inserting(index: Int, elements: Array<Any?>): Array<Any?> {
        if (index < 0 || index > size) throw IndexOutOfBoundsException("index: $index, size: $size")
        if (elements.isEmpty()) return this
        val copy = arrayOfNulls<Any?>(size + elements.size)
        copyInto(copy, 0, 0, index)
        elements.copyInto(copy, index)
        copyInto(copy, index + elements.size, index, size)
        return copy
    }

    private fun Array<Any?>.without(index: Int): Array<Any?> {
        val copy = arrayOfNulls<Any?>(size - 1)
        copyInto(copy, 0, 0, index)
        copyInto(copy, index, index + 1, size)
        return copy
    }

    override fun iterator(): MutableIterator<T> = SnapshotIterator(items, 0)

    override fun listIterator(): MutableListIterator<T> = SnapshotIterator(items, 0)

    override fun listIterator(index: Int): MutableListIterator<T> {
        val snapshot = items
        if (index < 0 || index > snapshot.size) throw IndexOutOfBoundsException("index: $index, size: ${snapshot.size}")
        return SnapshotIterator(snapshot, index)
    }

    private class SnapshotIterator<T>(private val snapshot: Array<Any?>, private var cursor: Int) : MutableListIterator<T> {
        override fun hasNext(): Boolean = cursor < snapshot.size
        override fun hasPrevious(): Boolean = cursor > 0
        override fun nextIndex(): Int = cursor
        override fun previousIndex(): Int = cursor - 1

        @Suppress("UNCHECKED_CAST")
        override fun next(): T {
            if (!hasNext()) throw NoSuchElementException()
            return snapshot[cursor++] as T
        }

        @Suppress("UNCHECKED_CAST")
        override fun previous(): T {
            if (!hasPrevious()) throw NoSuchElementException()
            return snapshot[--cursor] as T
        }

        override fun remove() = throw UnsupportedOperationException()
        override fun set(element: T) = throw UnsupportedOperationException()
        override fun add(element: T) = throw UnsupportedOperationException()
    }

    private companion object {
        val EMPTY = arrayOfNulls<Any?>(0)

        fun checkIndex(index: Int, size: Int) {
            if (index < 0 || index >= size) throw IndexOutOfBoundsException("index: $index, size: $size")
        }
    }
}
