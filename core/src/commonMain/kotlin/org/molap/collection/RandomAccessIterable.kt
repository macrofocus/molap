/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.collection

/**
 * An [Iterable] whose elements can also be read by their position.
 *
 * @author Luc Girardin
 */
interface RandomAccessIterable<T> : Iterable<T> {
    /** The number of elements. */
    fun size(): Int
    /** The element at the [index], from 0. */
    operator fun get(index: Int): T
}

/** The list as a [RandomAccessIterable], a view of it. */
fun <T> List<T>.asRandomAccessIterable(): RandomAccessIterable<T> {
    return object : RandomAccessIterable<T> {
        override fun size(): Int {
            return this@asRandomAccessIterable.size
        }

        override fun get(index: Int): T {
            return this@asRandomAccessIterable[index]
        }

        override fun iterator(): Iterator<T> {
            return this@asRandomAccessIterable.iterator()
        }
    }
}

/** A copy of the elements as a list. */
fun <T> RandomAccessIterable<T>.toArrayList(): List<T> {
    val list: ArrayList<T> = ArrayList(this.size())
    for (t in this.iterator()) {
        list.add(t)
    }
    return list
}
