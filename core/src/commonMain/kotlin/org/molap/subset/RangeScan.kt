/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.ColumnSlice
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.forEachDouble
import org.molap.dataframe.highBits
import org.molap.dataframe.longsAreObjects
import org.molap.dataframe.lowBits
import org.molap.dataframe.radixSort
import org.molap.dataframe.sortableBits

/**
 * The indices of the rows of [slice] whose number lies from [from] to [to] (both included), or outside ([to],
 * [from]) when [from] is greater (an inverted range), in order; null if the values are not numbers. Nulls and NaN are
 * never in the range. Read without boxing for the columns held unboxed, in two passes (counting, then filling): no
 * buffer of the size of the column is kept between scans.
 */
internal fun numbersInRange(slice: ColumnSlice, from: Double, to: Double): IntArray? {
    // Without branches on the values (`and`/`or` rather than `&&`/`||`, the index always written): the values of a
    // column come in no order, a branch per value would be mispredicted about as often as taken
    val inverted = from > to
    var count = 0
    val numbers = if (!inverted) {
        slice.forEachDouble { _, v -> count += if ((v >= from) and (v <= to)) 1 else 0 }
    } else {
        slice.forEachDouble { _, v -> count += if ((v > from) or (v < to)) 1 else 0 }
    }
    if (!numbers) return null
    // One more than needed: the index of a row out of the range is written past the last one kept, then overwritten
    val indices = IntArray(count + 1)
    var n = 0
    if (!inverted) {
        slice.forEachDouble { i, v -> indices[n] = i; n += if ((v >= from) and (v <= to)) 1 else 0 }
    } else {
        slice.forEachDouble { i, v -> indices[n] = i; n += if ((v > from) or (v < to)) 1 else 0 }
    }
    return indices.copyOf(count)
}

/**
 * A list of ints that grows without boxing them.
 *
 * @author Luc Girardin
 */
internal class IntArrayBuilder(capacity: Int = 16) {
    private var values = IntArray(capacity.coerceAtLeast(1))
    var size = 0
        private set

    fun add(value: Int) {
        if (size == values.size) values = values.copyOf(values.size * 2)
        values[size++] = value
    }

    fun toIntArray(): IntArray = values.copyOf(size)
}

/** The number at [index] of the slice, NaN for null or a value that is not a number. */
internal fun ColumnSlice.doubleAt(index: Int): Double {
    val a = address(index)
    if (a < 0) return Double.NaN
    return when (val c = column) {
        is DoubleColumn -> if (c.nulls?.get(a) == true) Double.NaN else c.values[a]
        is IntColumn -> if (c.isNull(a)) Double.NaN else c.values[a].toDouble()
        is LongColumn -> if (c.isNull(a)) Double.NaN else c.values[a].toDouble()
        else -> (c[a] as? Number)?.toDouble() ?: Double.NaN
    }
}

/** Whether [v] lies in the range of a range filter: from [from] to [to] included, or outside (to, from) if inverted. */
internal fun inNumberRange(v: Double, from: Double, to: Double): Boolean =
    if (from <= to) v >= from && v <= to else v > from || v < to

/** The index of [element] in the sorted [array], or a negative number if it is not there. */
internal fun sortedIndexOf(array: IntArray, element: Int): Int {
    var low = 0
    var high = array.size - 1
    while (low <= high) {
        val mid = (low + high) ushr 1
        val v = array[mid]
        if (v < element) low = mid + 1 else if (v > element) high = mid - 1 else return mid
    }
    return -(low + 1)
}

/**
 * The numbers of a column in their order, for the range filters that move (crossfilter.js's sorted dimensions): the
 * addresses of the rows holding a number sorted by it ([order], NaN left out) with those numbers ([values]), and the
 * addresses of the others ([missing]: null, NaN, not a number), each sorted. A range is then one or two intervals of
 * positions in [order], found by binary search, and the rows a move changes are those between the old and the new
 * bounds ([delta]): their number, not that of all the rows kept.
 *
 * @author Luc Girardin
 */
internal class SortedColumn private constructor(val slice: ColumnSlice, val order: IntArray, val values: DoubleArray, val missing: IntArray) {
    val size: Int get() = slice.size

    /** The positions in [order] of the numbers in the range (from [from] to [to], or outside (to, from) if inverted). */
    fun intervals(from: Double, to: Double): IntArray = if (from <= to) {
        intArrayOf(lowerBound(from), upperBound(to))
    } else {
        intArrayOf(0, lowerBound(to), upperBound(from), values.size)
    }

    /** The first position whose number is not below [x]. */
    private fun lowerBound(x: Double): Int {
        var low = 0
        var high = values.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (values[mid] < x) low = mid + 1 else high = mid
        }
        return low
    }

    /** The first position whose number is above [x]. */
    private fun upperBound(x: Double): Int {
        var low = 0
        var high = values.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (values[mid] <= x) low = mid + 1 else high = mid
        }
        return low
    }

    /** The addresses of the rows in the [intervals] (pairs of positions, start included, end excluded), sorted. */
    fun addresses(intervals: IntArray): IntArray {
        var count = 0
        for (k in intervals.indices step 2) count += maxOf(0, intervals[k + 1] - intervals[k])
        val result = IntArray(count)
        var n = 0
        for (k in intervals.indices step 2) for (p in intervals[k] until intervals[k + 1]) result[n++] = order[p]
        result.sort()
        return result
    }

    /**
     * The rows that leave and those that enter when a range goes from [old] to [new] (intervals of positions; null
     * for no range: every row, the missing ones too), each sorted: the positions in one and not the other.
     */
    fun delta(old: IntArray?, new: IntArray?): Pair<IntArray, IntArray> {
        val all = intArrayOf(0, values.size)
        val left = difference(old ?: all, new ?: all, if (old == null && new != null) missing else null)
        val entered = difference(new ?: all, old ?: all, if (new == null && old != null) missing else null)
        return left to entered
    }

    /** The addresses of the positions in [a] and not in [b] (both intervals of positions), with [extra] rows, sorted. */
    private fun difference(a: IntArray, b: IntArray, extra: IntArray?): IntArray {
        val result = IntArrayBuilder()
        for (k in a.indices step 2) {
            var start = a[k]
            val end = a[k + 1]
            // The parts of [start, end) outside every interval of b, in order (b's intervals are in order and apart)
            for (m in b.indices step 2) {
                val bs = b[m]
                val be = b[m + 1]
                if (be <= bs || be <= start) continue
                if (bs >= end) break
                for (p in start until minOf(bs, end)) result.add(order[p])
                start = maxOf(start, be)
                if (start >= end) break
            }
            for (p in start until end) result.add(order[p])
        }
        if (extra != null) for (r in extra) result.add(r)
        val array = result.toIntArray()
        array.sort()
        return array
    }

    /** Whether the row at [address] is left out by the range (from [from] to [to]): missing, or its number outside. */
    fun isFilteredAt(address: Int, from: Double, to: Double): Boolean {
        val v = slice.doubleAt(address)
        return v.isNaN() || !inNumberRange(v, from, to)
    }

    companion object {
        /** The numbers of [slice] sorted, null if its values are not numbers. */
        fun of(slice: ColumnSlice): SortedColumn? {
            val n = slice.size
            var count = 0
            if (!slice.forEachDouble { _, v -> if (!v.isNaN()) count++ }) return null
            val order = IntArray(count)
            var k = 0
            slice.forEachDouble { i, v -> if (!v.isNaN()) order[k++] = i }
            if (longsAreObjects) {
                // The bits of the order of Double.compareTo as two halves, as sortedAddresses makes them (Kotlin/JS)
                val high = IntArray(count)
                val low = IntArray(count)
                for (j in 0 until count) {
                    val d = slice.doubleAt(order[j])
                    var h = highBits(d)
                    var l = lowBits(d)
                    if (h < 0) { h = h.inv(); l = l.inv() } else h = h or Int.MIN_VALUE
                    high[j] = h
                    low[j] = l
                }
                radixSort(order, high, low)
            } else {
                val keys = LongArray(count) { sortableBits(slice.doubleAt(order[it])) }
                radixSort(order, keys)
            }
            val values = DoubleArray(count) { slice.doubleAt(order[it]) }
            val present = BooleanArray(n)
            for (a in order) present[a] = true
            val missing = IntArray(n - count)
            var m = 0
            for (i in 0 until n) if (!present[i]) missing[m++] = i
            return SortedColumn(slice, order, values, missing)
        }
    }
}
