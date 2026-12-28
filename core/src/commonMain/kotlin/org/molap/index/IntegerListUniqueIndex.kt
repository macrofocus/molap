/*
 * Copyright (c) 2021 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.index

import kotlin.math.min
import org.molap.platform.sharedLazy

/**
 * An index of unique integer keys (the keys need to be unique).
 *
 * @author Luc Girardin
 */
class IntegerListUniqueIndex(private val list: IntArray) : AbstractUniqueIndex<Int>() {
    /**
     * The addresses of the keys, made once when first needed: read without a lock after (each lookup locked it, which
     * the threads drawing the rows of a view waited for, one after the other). Without boxing: the rows a filter keeps
     * are a new index at each of its changes, and a HashMap<Int, Int> of them took 60 to 70 bytes a row.
     */
    private val lookup: IntKeyLookup by sharedLazy { IntKeyLookup(list) }

    override fun contains(key: Int): Boolean {
        return lookup.addressOf(key) >= 0
    }

    override fun getAddress(key: Int): Int {
        val address = lookup.addressOf(key)
        if (address < 0) throw NoSuchElementException("Key $key is missing in the index.")
        return address
    }

    override fun keys(): Iterable<Int> {
        return list.asIterable()
    }

    override fun getKey(i: Int): Int {
        return list[i]
    }

    override val size: Int
        get() = list.size

    override fun head(count: Int): UniqueIndex<Int> {
        return IntegerListUniqueIndex(list.copyOf(min(list.size, count)))
    }

    override fun tail(count: Int): UniqueIndex<Int> {
        return IntegerListUniqueIndex(list.copyOfRange(list.size - min(list.size, count), list.size))
    }

    override fun keepAddresses(addresses: IntArray): UniqueIndex<Int> {
        val keys = IntArray(addresses.size)
        for (i in addresses.indices) {
            keys[i] = list[addresses[i]]
        }
        // The keys at the addresses (the addresses themselves only when the keys are 0 until size)
        return integerIndexOf(keys)
    }
}

/** An index of the unique [keys]: a range when they follow each other (a filter keeping all the rows of a range). */
internal fun integerIndexOf(keys: IntArray): UniqueIndex<Int> {
    if (keys.isEmpty()) return IntegerListUniqueIndex(keys)
    for (i in 1 until keys.size) {
        if (keys[i] != keys[i - 1] + 1) return IntegerListUniqueIndex(keys)
    }
    return IntegerRangeUniqueIndex(keys[0], keys[keys.size - 1])
}

/**
 * The address of each of the unique [keys], without boxing. Keys in ascending order (those kept by a filter) are
 * looked up in place, others in a copy in that order with their addresses (8 bytes a key). When the range of the keys
 * is at most [MAX_SPREAD] times their number, a bitset of the range with the number of keys before each of its words
 * gives the position of a key in constant time (0.19 byte per value of the range, at most 12 bytes a key); sparser keys
 * are found by a binary search.
 *
 * @author Luc Girardin
 */
internal class IntKeyLookup(keys: IntArray) {
    /** The keys in ascending order. */
    private val sorted: IntArray

    /** The address of each key of [sorted], null when the keys were in ascending order already. */
    private val addresses: IntArray?

    private val min: Int
    private val max: Int

    /** One bit per value from [min] to [max], set for the keys; null for a binary search. */
    private val bits: LongArray?

    /** The number of keys before each word of [bits]. */
    private val ranks: IntArray?

    init {
        val n = keys.size
        var ascending = true
        for (i in 1 until n) {
            if (keys[i] <= keys[i - 1]) {
                ascending = false
                break
            }
        }
        if (ascending) {
            sorted = keys
            addresses = null
        } else {
            // The key in the upper half and its address in the lower one: the longs sort in the order of the keys
            val pairs = LongArray(n) { (keys[it].toLong() shl 32) or it.toLong() }
            pairs.sort()
            sorted = IntArray(n) { (pairs[it] shr 32).toInt() }
            addresses = IntArray(n) { pairs[it].toInt() }
        }
        min = if (n > 0) sorted[0] else 0
        max = if (n > 0) sorted[n - 1] else -1
        val range = max.toLong() - min.toLong() + 1
        if (n > 0 && range <= MAX_SPREAD * n && range <= Int.MAX_VALUE) {
            val words = ((range + 63) ushr 6).toInt()
            val bits = LongArray(words)
            for (key in sorted) {
                val offset = key - min
                bits[offset ushr 6] = bits[offset ushr 6] or (1L shl (offset and 63))
            }
            val ranks = IntArray(words)
            var count = 0
            for (w in 0 until words) {
                ranks[w] = count
                count += bits[w].countOneBits()
            }
            this.bits = bits
            this.ranks = ranks
        } else {
            bits = null
            ranks = null
        }
    }

    /** The address of [key], or -1 when it is not one of the keys. */
    fun addressOf(key: Int): Int {
        if (key < min || key > max) return -1
        val position = positionOf(key)
        if (position < 0) return -1
        val addresses = addresses
        return if (addresses != null) addresses[position] else position
    }

    /** The position of [key] in [sorted], or -1. */
    private fun positionOf(key: Int): Int {
        val bits = bits
        if (bits != null) {
            val offset = key - min
            val word = bits[offset ushr 6]
            val bit = 1L shl (offset and 63)
            if (word and bit == 0L) return -1
            return ranks!![offset ushr 6] + (word and (bit - 1)).countOneBits()
        }
        // IntArray.binarySearch is only on the JVM
        var lo = 0
        var hi = sorted.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val k = sorted[mid]
            when {
                k < key -> lo = mid + 1
                k > key -> hi = mid - 1
                else -> return mid
            }
        }
        return -1
    }

    companion object {
        /** The bitset is used when the range of the keys is at most this many times their number. */
        const val MAX_SPREAD = 64L
    }
}
