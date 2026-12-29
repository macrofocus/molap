/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.sql

import org.molap.dataframe.ColumnSlice
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.columnSlice
import org.molap.dataframe.exactly
import org.molap.dataframe.filterRows
import org.molap.dataframe.toColumnStore

/**
 * The rows of a recursive query with UNION, each once. Holds the numbers of the rows by the hash of their values only: the values are
 * in the parts, which the query keeps anyway.
 *
 * @author Luc Girardin
 */
internal class SeenRows {
    /** The numbers of the rows from 1, 0 where there is none, at the place of their hash or after it. */
    private var places = IntArray(64)
    private var hashes = IntArray(64)
    private var count = 0
    private val parts = ArrayList<List<ColumnSlice>>()

    /** The number of the first row of each part. */
    private val starts = ArrayList<Int>()

    /** The rows of the [store] that are not there yet, which then are. */
    fun fresh(store: ColumnStoreDataFrame<Int, String>): ColumnStoreDataFrame<Int, String> {
        val slices = store.columns().map { store.columnSlice(it)!! }
        val before = count
        val kept = IntArray(store.rowCount)
        for (row in 0 until store.rowCount) {
            var hash = 0
            for (slice in slices) hash = hash.rotateLeft(13) * -0x61c88647 + (exactly(slice[row])?.hashCode() ?: 0)
            hash = (hash xor (hash ushr 15)) * -0x7a143589
            hash = hash xor (hash ushr 13)
            var place = hash and (places.size - 1)
            while (places[place] != 0) {
                if (hashes[place] == hash) {
                    val other = places[place] - 1
                    if (if (other >= before) isSame(slices, row, slices, kept[other - before]) else isSame(slices, row, other)) break
                }
                place = (place + 1) and (places.size - 1)
            }
            if (places[place] != 0) continue
            kept[count - before] = row
            count++
            places[place] = count
            hashes[place] = hash
            if (count > places.size / 4 * 3) grow()
        }
        val fresh = if (count - before == store.rowCount) store else store.filterRows { kept.copyOf(count - before) }.toColumnStore()
        if (count > before) {
            parts.add(fresh.columns().map { fresh.columnSlice(it)!! })
            starts.add(before)
        }
        return fresh
    }

    /** Whether the row [row] of the [slices] is that of the number [other] of an earlier part. */
    private fun isSame(slices: List<ColumnSlice>, row: Int, other: Int): Boolean {
        val part = starts.binarySearch(other).let { if (it >= 0) it else -it - 2 }
        return isSame(slices, row, parts[part], other - starts[part])
    }

    private fun isSame(slices: List<ColumnSlice>, row: Int, others: List<ColumnSlice>, other: Int): Boolean =
        slices.indices.all { isSame(exactly(slices[it][row]), exactly(others[it][other])) }

    // NaN is the same as itself also in JavaScript
    private fun isSame(a: Any?, b: Any?): Boolean = if (a is Double && b is Double) a.compareTo(b) == 0 else a == b

    private fun grow() {
        val (before, hashed) = places to hashes
        places = IntArray(before.size * 2)
        hashes = IntArray(before.size * 2)
        for (k in before.indices) {
            if (before[k] == 0) continue
            var place = hashed[k] and (places.size - 1)
            while (places[place] != 0) place = (place + 1) and (places.size - 1)
            places[place] = before[k]
            hashes[place] = hashed[k]
        }
    }
}
