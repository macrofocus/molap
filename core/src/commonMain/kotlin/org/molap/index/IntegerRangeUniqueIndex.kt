/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.index


/**
 * The integers from [from] to [to], both included, as keys: none is stored. It is the index of the rows that are only
 * numbered.
 *
 * @author Luc Girardin
 */
class IntegerRangeUniqueIndex(private val from: Int, private val to: Int) : AbstractUniqueIndex<Int>() {
    override fun getAddress(key: Int): Int {
        return if (contains(key)) key - from else -1
    }

    // [from] and [to] are both included: the first count keys end at from + count - 1
    override fun head(count: Int): UniqueIndex<Int> {
        return IntegerRangeUniqueIndex(from, from + minOf(count, size) - 1)
    }

    override fun tail(count: Int): UniqueIndex<Int> {
        return IntegerRangeUniqueIndex(to - minOf(count, size) + 1, to)
    }

    override operator fun contains(key: Int): Boolean {
        return key >= from && key <= to
    }

    override fun getKey(i: Int): Int {
        return from + i
    }

    override fun keys(): Iterable<Int> {
        return object : Iterable<Int> {
            override fun iterator(): Iterator<Int> {
                return object : MutableIterator<Int> {
                    var i = from
                    override fun hasNext(): Boolean {
                        return i <= to
                    }

                    override fun next(): Int {
                        return i++
                    }

                    override fun remove() {
                        throw UnsupportedOperationException()
                    }
                }
            }
        }
    }

    override val size: Int
        get() = to - from + 1

    override fun keepAddresses(addresses: IntArray): UniqueIndex<Int> {
        // the rows of a table numbered from 0 are their keys: the addresses themselves, which the views keep as they are
        if (from == 0) return integerIndexOf(addresses)
        val keys = IntArray(addresses.size)
        for (i in addresses.indices) {
            keys[i] = from + addresses[i]
        }
        return integerIndexOf(keys)
    }

    override fun toString(): String {
        return "IntegerRangeUniqueIndex{" +
                "from=" + from +
                ", to=" + to +
                '}'
    }

}
