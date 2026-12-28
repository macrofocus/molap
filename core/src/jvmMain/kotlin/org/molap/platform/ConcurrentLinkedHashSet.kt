/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.platform

/**
 * A set safe for concurrent use that keeps the order of insertion, its iterators going through a snapshot of it (as
 * those of a CopyOnWriteArrayList, which it used to hold: they never fail when the set changes meanwhile, and their
 * remove() removes from the set).
 *
 * The elements are in a [LinkedHashSet] guarded by a lock: adding n elements takes O(n), where the copy of the list on
 * every addition took O(n²) (selecting 250,000 rows took 12 s). The snapshot is made at the first iteration after a
 * change, and shared by the iterations until the next one.
 *
 * @author Luc Girardin
 */
internal class ConcurrentLinkedHashSet<K> : MutableSet<K> {
    private val lock = Any()
    private val set = LinkedHashSet<K>()

    /** The elements in order, for the iterators, null after a change until the next iteration. */
    @Volatile
    private var snapshot: List<K>? = null

    override fun add(element: K): Boolean = synchronized(lock) {
        set.add(element).also { if (it) snapshot = null }
    }

    override fun addAll(elements: Collection<K>): Boolean = synchronized(lock) {
        var changed = false
        for (element in elements) changed = set.add(element) || changed
        if (changed) snapshot = null
        changed
    }

    override fun clear() = synchronized(lock) {
        if (set.isNotEmpty()) {
            set.clear()
            snapshot = null
        }
    }

    override fun contains(element: K): Boolean = synchronized(lock) { set.contains(element) }

    override fun containsAll(elements: Collection<K>): Boolean = synchronized(lock) { set.containsAll(elements) }

    override fun isEmpty(): Boolean = synchronized(lock) { set.isEmpty() }

    private fun elements(): List<K> = snapshot ?: synchronized(lock) {
        snapshot ?: ArrayList(set).also { snapshot = it }
    }

    override fun iterator(): MutableIterator<K> {
        val iterator = elements().iterator()
        return object : MutableIterator<K> {
            private var last: K? = null
            private var hasLast = false

            override fun hasNext() = iterator.hasNext()

            override fun next(): K = iterator.next().also {
                last = it
                hasLast = true
            }

            override fun remove() {
                check(hasLast) { "next() not called" }
                @Suppress("UNCHECKED_CAST")
                this@ConcurrentLinkedHashSet.remove(last as K)
                hasLast = false
            }
        }
    }

    override fun remove(element: K): Boolean = synchronized(lock) {
        set.remove(element).also { if (it) snapshot = null }
    }

    override fun removeAll(elements: Collection<K>): Boolean = synchronized(lock) {
        var changed = false
        for (element in elements) changed = set.remove(element) || changed
        if (changed) snapshot = null
        changed
    }

    override fun retainAll(elements: Collection<K>): Boolean = synchronized(lock) {
        val keep = if (elements is Set<*>) elements else elements.toHashSet()
        set.retainAll(keep).also { if (it) snapshot = null }
    }

    override val size: Int
        get() = synchronized(lock) { set.size }

    fun toArray(): Array<Any?> = elements().toTypedArray<Any?>()

    fun <T : Any?> toArray(a: Array<T>): Array<T> = ArrayList(elements()).toArray(a)

    override fun equals(other: Any?): Boolean = other is Set<*> && other.size == size && other.containsAll(elements())

    override fun hashCode(): Int = elements().sumOf { it?.hashCode() ?: 0 }

    override fun toString(): String = elements().toString()
}
