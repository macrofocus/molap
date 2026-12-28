/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.platform

import kotlin.concurrent.Volatile

/**
 * A map that several threads may read and change at once: a [LinkedHashMap] with a lock. Its keys, values and entries are those
 * that it had when asked for: a change does not show in them, nor one of them in the map.
 *
 * @author Luc Girardin
 */
internal class LockedMap<K, V> : MutableMap<K, V> {
    private val monitor = Monitor()
    private val map = LinkedHashMap<K, V>()

    private fun copy(): LinkedHashMap<K, V> = lock(monitor) { LinkedHashMap(map) }

    override val size: Int get() = lock(monitor) { map.size }
    override fun isEmpty(): Boolean = size == 0
    override fun containsKey(key: K): Boolean = lock(monitor) { map.containsKey(key) }
    override fun containsValue(value: V): Boolean = copy().containsValue(value)
    override fun get(key: K): V? = lock(monitor) { map[key] }
    override fun put(key: K, value: V): V? = lock(monitor) { map.put(key, value) }
    override fun putAll(from: Map<out K, V>) = lock(monitor) { map.putAll(from) }
    override fun remove(key: K): V? = lock(monitor) { map.remove(key) }
    override fun clear() = lock(monitor) { map.clear() }

    override val keys: MutableSet<K> get() = copy().keys
    override val values: MutableCollection<V> get() = copy().values
    override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = copy().entries

    override fun equals(other: Any?): Boolean = other === this || copy() == other
    override fun hashCode(): Int = copy().hashCode()
    override fun toString(): String = copy().toString()
}

/**
 * A set that several threads may read and change at once and that keeps the order of insertion, as ConcurrentLinkedHashSet on
 * the JVM: a [LinkedHashSet] with a lock. Its iterators go through a snapshot, made at the first iteration after a change, and
 * their remove() removes from the set.
 *
 * @author Luc Girardin
 */
internal class LockedLinkedHashSet<T> : MutableSet<T> {
    private val monitor = Monitor()
    private val set = LinkedHashSet<T>()

    /** The elements in order, for the iterators, null after a change until the next iteration. */
    @Volatile
    private var snapshot: List<T>? = null

    private fun elements(): List<T> = snapshot ?: lock(monitor) { snapshot ?: ArrayList(set).also { snapshot = it } }

    private inline fun change(change: () -> Boolean): Boolean = lock(monitor) { change().also { if (it) snapshot = null } }

    override val size: Int get() = lock(monitor) { set.size }
    override fun isEmpty(): Boolean = size == 0
    override fun contains(element: T): Boolean = lock(monitor) { set.contains(element) }
    override fun containsAll(elements: Collection<T>): Boolean = lock(monitor) { set.containsAll(elements) }
    override fun add(element: T): Boolean = change { set.add(element) }
    override fun addAll(elements: Collection<T>): Boolean = change { set.addAll(elements) }
    override fun remove(element: T): Boolean = change { set.remove(element) }
    override fun removeAll(elements: Collection<T>): Boolean = change { set.removeAll(elements) }
    override fun retainAll(elements: Collection<T>): Boolean = change { set.retainAll(elements) }

    override fun clear() {
        change { set.isNotEmpty().also { set.clear() } }
    }

    override fun iterator(): MutableIterator<T> {
        val iterator = elements().iterator()
        return object : MutableIterator<T> {
            private var last: List<T> = emptyList()

            override fun hasNext() = iterator.hasNext()

            override fun next(): T = iterator.next().also { last = listOf(it) }

            override fun remove() {
                check(last.isNotEmpty()) { "next() not called" }
                this@LockedLinkedHashSet.remove(last[0])
                last = emptyList()
            }
        }
    }

    override fun equals(other: Any?): Boolean = other === this || other is Set<*> && other.size == size && other.containsAll(elements())
    override fun hashCode(): Int = elements().sumOf { it?.hashCode() ?: 0 }
    override fun toString(): String = elements().toString()
}
