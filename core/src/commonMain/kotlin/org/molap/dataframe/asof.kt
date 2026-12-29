/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.dataframe

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.molap.datetime.DateTimeTz
import kotlin.math.abs
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Which row of the other data frame [mergeAsof] takes for a row: the last before, the first after, or the closest.
 *
 * @author Luc Girardin
 */
enum class AsofDirection {
    /** The last row whose key is at most the row's (before it if not allowExactMatches). */
    BACKWARD,

    /** The first row whose key is at least the row's (after it if not allowExactMatches). */
    FORWARD,

    /** The row whose key is closest to the row's, the one before it if two are as close. */
    NEAREST,
}

/**
 * How [mergeAsof] pairs the rows: for each row of the left, the row of the right with the same values of [rightBy] as
 * those of [leftBy] in it, and the key of [rightOn] nearest that of [leftOn] in the [direction], within [tolerance]
 * (a Number for keys that are numbers, a [Duration] for times), -1 if none.
 *
 * @author Luc Girardin
 */
internal class AsofMatch<C>(
    private val leftOn: C,
    private val rightOn: C,
    private val leftBy: List<C>,
    private val rightBy: List<C>,
    private val direction: AsofDirection,
    private val tolerance: Any?,
    private val allowExactMatches: Boolean,
) {
    fun validate(left: DataFrame<*, C, *>, right: DataFrame<*, C, *>) {
        require(leftBy.size == rightBy.size) { "As many columns to match by on both sides: $leftBy, $rightBy" }
        val lt = left.getColumnClass(leftOn)
        val rt = right.getColumnClass(rightOn)
        val numbers = lt in ColumnSlice.NUMERIC && rt in ColumnSlice.NUMERIC
        require(numbers || (lt == rt && lt in TIMES)) {
            "The keys $leftOn (${lt.simpleName}) and $rightOn (${rt.simpleName}) are not both numbers, nor times of the same class"
        }
        when (tolerance) {
            null -> {}
            is Number -> require(numbers && tolerance.toDouble() >= 0) { "A tolerance of $tolerance for keys of ${lt.simpleName}: a Duration for times, a positive Number for numbers" }
            is Duration -> require(!numbers && !tolerance.isNegative()) { "A tolerance of $tolerance for keys of ${lt.simpleName}: a positive Number for numbers, a Duration for times" }
            else -> throw IllegalArgumentException("A tolerance is a Number or a Duration: $tolerance")
        }
    }

    /**
     * The address of the right row of each left row, -1 if none. The series (the values of the columns to match by) are
     * coded as the equi-joins code their keys ([joinHeads]); the right rows of each series sorted by their keys at once
     * (a radix sort of all of them, unless already in order, then a counting sort by series, stable), their keys copied
     * in that order; each left row then searched for among those of its series, from where the last row of that series
     * was found (rows in order, as series of times mostly are, found in a step or two), in chunks of the left rows.
     */
    fun match(left: DataFrame<*, C, *>, right: DataFrame<*, C, *>): IntArray {
        val leftKeys = keys(left, leftOn)
        val rightKeys = keys(right, rightOn)
        val limit = when (tolerance) {
            is Number -> tolerance.toDouble()
            is Duration -> tolerance.inWholeMilliseconds.toDouble()
            else -> Double.POSITIVE_INFINITY
        }
        val m = right.rowCount

        // the series of each right row and of each left row (-1: none)
        val series = series(left, right)
        val groups = series.count
        val rightGroups = series.right
        val leftGroups = series.left

        // the right rows with a key, by key (stable), then by series (stable): each series' rows in the order of their keys
        val sorted = SortedKeys.inChunks(rightKeys, rightGroups, groups) ?: SortedKeys.of(rightKeys, rightGroups, groups)
        val bounds = sorted.bounds
        val rows = sorted.rows
        val sortedKeys = sorted.keys

        val result = IntArray(left.rowCount)
        val n = result.size
        val hinted = groups <= HINTED_GROUPS
        val inclusive = allowExactMatches
        overBlocks(n, joinChunks(n)) { _, from, to ->
            // where the last row of each series was found in this chunk (few series: one each; else none kept)
            if (direction == AsofDirection.BACKWARD) {
                val hints = if (hinted) noRows(groups) else IntArray(0)
                inBlocks(from, to) { a, b -> matchBackward(leftGroups, leftKeys, bounds, sortedKeys, rows, hints, hinted, inclusive, limit, result, a, b) }
            } else {
                val hints = if (hinted) IntArray(groups) { bounds[it] } else IntArray(0)
                val nearest = direction == AsofDirection.NEAREST
                inBlocks(from, to) { a, b -> matchOther(leftGroups, leftKeys, bounds, sortedKeys, rows, hints, hinted, inclusive, limit, nearest, result, a, b) }
            }
        }
        return result
    }

    /** The series of the rows: [count] of them, that of each [right] row and of each [left] row (-1: none, never matched). */
    private class Series(val count: Int, val right: IntArray, val left: IntArray)

    /**
     * The series of the rows of both data frames: one if no columns to match by; the codes of the right's dictionary
     * if the one column to match by is held in a dictionary on both sides (each code of the left's dictionary looked up
     * once); else the keys as an equi-join matches them ([joinHeads]), a series for each first right row of a key.
     */
    private fun series(left: DataFrame<*, C, *>, right: DataFrame<*, C, *>): Series {
        val n = left.rowCount
        val m = right.rowCount
        if (leftBy.isEmpty()) return Series(1, IntArray(m), IntArray(n))
        if (leftBy.size == 1) {
            val leftSlice = left.columnSlice(leftBy[0])
            val rightSlice = right.columnSlice(rightBy[0])
            val l = leftSlice?.column as? DictionaryColumn<*>
            val r = rightSlice?.column as? DictionaryColumn<*>
            if (leftSlice != null && rightSlice != null && l != null && r != null && !areOfSeveralNumbers(l.type, r.type)) {
                val rightCodes = r.codes
                val rights = headsInChunks(m) { j -> val a = rightSlice.address(j); if (a < 0) -1 else rightCodes[a] }
                // the dictionary's values distinct: one code each
                val codeOf = HashMap<Any?, Int>(r.dictionary.size * 2)
                for (code in r.dictionary.indices) codeOf[r.dictionary[code]] = code
                val byCode = IntArray(l.dictionary.size) { codeOf[l.dictionary[it]] ?: -1 }
                val leftCodes = l.codes
                val lefts = headsInChunks(n) { i ->
                    val a = leftSlice.address(i)
                    val code = if (a < 0) -1 else leftCodes[a]
                    if (code < 0) -1 else byCode[code]
                }
                return Series(r.dictionary.size, rights, lefts)
            }
        }
        val (heads, next) = joinHeads(left, right, leftBy, rightBy)
        val rights = noRows(m)
        var count = 0
        for (j in 0 until m) {
            if (rights[j] >= 0) continue
            val g = count++
            var k = j
            while (k >= 0) { rights[k] = g; k = next[k] }
        }
        return Series(count, rights, headsInChunks(n) { i -> val h = heads[i]; if (h < 0) -1 else rights[h] })
    }

    /** The keys of a column as doubles: numbers as they are, times in milliseconds from the epoch; NaN for null. */
    private fun keys(df: DataFrame<*, C, *>, column: C): DoubleArray {
        val type = df.getColumnClass(column)
        if (type in ColumnSlice.NUMERIC) return df.doublesOf(column).first
        val n = df.rowCount
        val keys = DoubleArray(n)
        // read where they are (no copy of the values), in chunks
        val slice = df.columnSlice(column)
        if (slice != null) {
            overRows(n, joinChunks(n)) { from, to -> for (i in from until to) keys[i] = millis(slice[i], type) }
        } else {
            val values = df.readValues(column)
            overRows(n, joinChunks(n)) { from, to -> for (i in from until to) keys[i] = millis(values[i], type) }
        }
        return keys
    }

    /** A time in milliseconds from the epoch (a date or a time without a time zone as in UTC); NaN for null. */
    private fun millis(value: Any?, type: KClass<*>): Double = when (value) {
        null -> Double.NaN
        is Instant -> value.toEpochMilliseconds().toDouble()
        is DateTimeTz -> value.datetime.toEpochMilliseconds().toDouble()
        is LocalDateTime -> value.toInstant(TimeZone.UTC).toEpochMilliseconds().toDouble()
        is LocalDate -> value.toEpochDays().toDouble() * 86_400_000
        else -> throw IllegalArgumentException("Not a key of $type: $value")
    }

    private companion object {
        /** The most series whose last positions each chunk of left rows keeps. */
        const val HINTED_GROUPS = 1 shl 16

        val TIMES: Set<KClass<*>> = setOf(LocalDate::class, LocalDateTime::class, Instant::class, DateTimeTz::class)
    }
}

/**
 * The right rows of an [AsofMatch] with a key and a series, those of each series in the order of their keys: those of
 * series g at [bounds] g until [bounds] g + 1 - 2 of [rows], and their [keys], after a key of -∞ and before one of +∞,
 * both of row -1: the search within a series needs no test of its bounds, and the row before its first key is -1 (no
 * match).
 */
private class SortedKeys(val bounds: IntArray, val rows: IntArray, val keys: DoubleArray) {
    companion object {
        /** The [bounds] of series of [sizes] rows (that of series g at g + 1, [sizes] of one more). */
        private fun boundsOf(sizes: IntArray): IntArray {
            for (g in 1 until sizes.size) sizes[g] += sizes[g - 1]
            return IntArray(sizes.size) { sizes[it] + 2 * it + 1 }
        }

        /** Room for [valid] rows of the series of [bounds], the keys around those of each series put. */
        private fun empty(bounds: IntArray, valid: Int): SortedKeys {
            val groups = bounds.size - 1
            val rows = IntArray(valid + 2 * groups)
            val keys = DoubleArray(valid + 2 * groups)
            for (g in 0 until groups) {
                keys[bounds[g] - 1] = Double.NEGATIVE_INFINITY; rows[bounds[g] - 1] = -1
                keys[bounds[g + 1] - 2] = Double.POSITIVE_INFINITY; rows[bounds[g + 1] - 2] = -1
            }
            return SortedKeys(bounds, rows, keys)
        }

        /**
         * Those of [rightKeys] in order already (as times mostly are), in chunks: each row counted, then put after those
         * of its series before it. Null if they are not in order, or the series too many for counts of all in each chunk.
         */
        fun inChunks(rightKeys: DoubleArray, series: IntArray, groups: Int): SortedKeys? {
            val m = rightKeys.size
            val chunks = joinChunks(m)
            if (chunks < 2 || groups.toLong() * chunks > m) return null
            // of each chunk: the counts, and its first and last key; null if out of order
            val ends = overBlocks(m, chunks) { _, from, to ->
                val counts = IntArray(groups)
                val end = doubleArrayOf(Double.NaN, Double.NEGATIVE_INFINITY, 0.0)
                inBlocks(from, to) { a, b ->
                    var last = end[1]
                    var ordered = true
                    for (j in a until b) {
                        val k = rightKeys[j]
                        val g = series[j]
                        if (k.isNaN() || g < 0) continue
                        counts[g]++
                        if (end[0].isNaN()) end[0] = k
                        if (k < last) ordered = false
                        last = k
                    }
                    end[1] = last
                    if (!ordered) end[2] = 1.0
                }
                counts to end
            }
            var last = Double.NEGATIVE_INFINITY
            for ((_, end) in ends) {
                if (end[0].isNaN()) continue
                if (end[2] != 0.0 || end[0] < last) return null
                last = end[1]
            }
            val sizes = IntArray(groups + 1)
            for ((counts, _) in ends) for (g in 0 until groups) sizes[g + 1] += counts[g]
            val bounds = boundsOf(sizes)
            val sorted = empty(bounds, sizes[groups])
            val counts = ends.map { it.first }
            startsByChunk(counts, bounds, groups)
            overBlocks(m, chunks) { c, from, to ->
                val at = counts[c]
                val rows = sorted.rows
                val keys = sorted.keys
                inBlocks(from, to) { a, b ->
                    for (j in a until b) {
                        val k = rightKeys[j]
                        val g = series[j]
                        if (k.isNaN() || g < 0) continue
                        val p = at[g]++
                        rows[p] = j
                        keys[p] = k
                    }
                }
            }
            return sorted
        }

        /** Those of [rightKeys] in any order: sorted by a radix sort of all of them, then a counting sort by series. */
        fun of(rightKeys: DoubleArray, series: IntArray, groups: Int): SortedKeys {
            var valid = 0
            var inOrder = true
            var last = Double.NEGATIVE_INFINITY
            for (j in rightKeys.indices) {
                val k = rightKeys[j]
                if (k.isNaN() || series[j] < 0) continue
                valid++
                if (k < last) inOrder = false
                last = k
            }
            val byKey = IntArray(valid)
            var n = 0
            for (j in rightKeys.indices) if (!rightKeys[j].isNaN() && series[j] >= 0) byKey[n++] = j
            if (!inOrder) radixSort(byKey, LongArray(valid) { sortable(rightKeys[byKey[it]]) })
            val sizes = IntArray(groups + 1)
            for (j in byKey) sizes[series[j] + 1]++
            val bounds = boundsOf(sizes)
            val sorted = empty(bounds, valid)
            val at = bounds.copyOf(groups)
            for (j in byKey) {
                val p = at[series[j]]++
                sorted.rows[p] = j
                sorted.keys[p] = rightKeys[j]
            }
            return sorted
        }

        /** A double as a long whose unsigned order is that of the doubles (NaN aside). */
        private fun sortable(d: Double): Long {
            val bits = d.toRawBits()
            return if (bits < 0) bits.inv() else bits xor Long.MIN_VALUE
        }
    }
}

/**
 * The right row of each left row of [from, to) of a backward [AsofMatch]: the last of its series ([leftGroups], whose
 * rows are those from [bounds] g until [bounds] g + 1 - 2 of [rows], their keys [sortedKeys] in order, after a key of -∞
 * and before one of +∞, both of row -1) whose key is below its key (or at it, if [inclusive]), within [limit]; -1 if
 * none (the row of the -∞ before the first key, or too far). With [hinted], [hints] g is where
 * the last row of series g was found in this chunk (-1: none yet): the next one, at a later time, is found by stepping
 * on from there one key at a time, until the +∞ at the latest; the first one of a series, one at an earlier time and
 * one at +∞ by a binary search. Few branches, each taken from the start: the JIT compiles it once, not again on a
 * branch it had not seen taken (all the threads then thrown back to the interpreter). A function of its own, on arrays.
 */
private fun matchBackward(
    leftGroups: IntArray, leftKeys: DoubleArray, bounds: IntArray, sortedKeys: DoubleArray, rows: IntArray,
    hints: IntArray, hinted: Boolean, inclusive: Boolean, limit: Double, result: IntArray, from: Int, to: Int,
) {
    for (i in from until to) {
        val g = leftGroups[i]
        val x = leftKeys[i]
        if (g < 0 || x.isNaN()) { result[i] = -1; continue }
        val lo = bounds[g]
        var p = if (hinted) hints[g] else -1
        if (p < 0 || x == Double.POSITIVE_INFINITY || !below(sortedKeys[p - 1], x, inclusive)) {
            p = binaryUpper(sortedKeys, lo, bounds[g + 1] - 2, x, inclusive)
        } else {
            // the +∞ after the series stops it
            while (below(sortedKeys[p], x, inclusive)) p++
        }
        if (hinted) hints[g] = p
        // before the first key of the series: the -∞, of row -1 whatever the limit
        result[i] = if (x - sortedKeys[p - 1] <= limit) rows[p - 1] else -1
    }
}

/** The first position in [lo, hi) of the [keys] (in order) whose key is above [x] (or at it, unless [inclusive]). */
private fun binaryUpper(keys: DoubleArray, lo: Int, hi: Int, x: Double, inclusive: Boolean): Int {
    var a = lo
    var b = hi
    while (a < b) {
        val mid = (a + b) ushr 1
        if (below(keys[mid], x, inclusive)) a = mid + 1 else b = mid
    }
    return a
}

/** [matchBackward] forward, or to the [nearest] row (the one before if two are as close). */
private fun matchOther(
    leftGroups: IntArray, leftKeys: DoubleArray, bounds: IntArray, sortedKeys: DoubleArray, rows: IntArray,
    hints: IntArray, hinted: Boolean, inclusive: Boolean, limit: Double, nearest: Boolean, result: IntArray, from: Int, to: Int,
) {
    for (i in from until to) {
        val g = leftGroups[i]
        val x = leftKeys[i]
        if (g < 0 || x.isNaN()) { result[i] = -1; continue }
        val lo = bounds[g]
        val hi = bounds[g + 1] - 2
        // the first position above x (at or above it if not inclusive), then the first at or above x (above if not)
        val upper = upperBound(sortedKeys, lo, hi, if (hinted) hints[g] else lo, x, inclusive)
        if (hinted) hints[g] = upper
        val first = upperBound(sortedKeys, lo, hi, upper, x, !inclusive)
        val after = if (first < hi) first else -1
        val p = if (!nearest) after else {
            val before = if (upper > lo) upper - 1 else -1
            when {
                before < 0 -> after
                after < 0 -> before
                x - sortedKeys[before] <= sortedKeys[after] - x -> before
                else -> after
            }
        }
        result[i] = if (p >= 0 && abs(sortedKeys[p] - x) <= limit) rows[p] else -1
    }
}

/**
 * The first position in [lo, hi) of the [keys] (in order) whose key is above [x] (or at it, unless [inclusive]: x is
 * then counted as below), searched from [hint] outwards by doubling steps, then by halving them: a step or two when the
 * hint is where the last, smaller key was found.
 */
private fun upperBound(keys: DoubleArray, lo: Int, hi: Int, hint: Int, x: Double, inclusive: Boolean): Int {
    var a: Int
    var b: Int
    val h = if (hint < lo) lo else if (hint > hi) hi else hint
    if (h < hi && (keys[h] < x || (inclusive && keys[h] == x))) {
        // forwards: the answer is after h
        a = h + 1
        b = a
        var step = 1
        while (b < hi && (keys[b] < x || (inclusive && keys[b] == x))) { a = b + 1; b += step; step = step shl 1 }
        if (b > hi) b = hi
    } else {
        // backwards: the answer is at h or before
        b = h
        a = b - 1
        var step = 1
        while (a >= lo && !(keys[a] < x || (inclusive && keys[a] == x))) { b = a; a -= step; step = step shl 1 }
        a = if (a < lo) lo else a + 1
    }
    while (a < b) {
        val mid = (a + b) ushr 1
        if (keys[mid] < x || (inclusive && keys[mid] == x)) a = mid + 1 else b = mid
    }
    return a
}

/** Whether a [key] is below [x] (or at it, if [inclusive]). */
@Suppress("NOTHING_TO_INLINE")
private inline fun below(key: Double, x: Double, inclusive: Boolean): Boolean = key < x || (inclusive && key == x)
