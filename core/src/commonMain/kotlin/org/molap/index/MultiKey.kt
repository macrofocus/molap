/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.index

// The key of several values (some may be null), equal to another of the same values
/**
 * A key made of several values, for what no single one identifies: equal when its values are, in the same order, and
 * compared by the first that differ.
 *
 * @author Luc Girardin
 */
class MultiKey(vararg values: Any?) : Comparable<Any?> {
    private val array: Array<out Any?>
    /** The value at the position [i], from 0. */
    operator fun get(i: Int): Any? {
        return array[i]
    }

    /** The number of values. */
    val size: Int
        get() = array.size

    override fun equals(o: Any?): Boolean {
        if (this === o) return true
        if (o == null || this::class != o::class) return false
        val multiKey = o as MultiKey

        return array.contentEquals(multiKey.array)
    }

    override fun hashCode(): Int {
        return array.contentHashCode()
    }

    override fun compareTo(other: Any?): Int {
        return if (other is MultiKey) {
            val a = this
            val a2 = other
            if (a === a2) return 0
            val length = a.array.size
            if (a2.array.size != length) return 1
            for (i in 0 until length) {
                @Suppress("UNCHECKED_CAST")
                val o1 = a.array[i] as Comparable<Any>?
                @Suppress("UNCHECKED_CAST")
                val o2 = a2.array[i] as Comparable<Any>?
                if (!(o1 == null || o2 == null)) {
                    val c = o1.compareTo(o2)
                    if (c != 0) {
                        return c
                    }
                }
            }
            0
        } else {
            -1
        }
    }

    override fun toString(): String {
        return array.contentToString()
    }

    init {
        array = values
    }
}
