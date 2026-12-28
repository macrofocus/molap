/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.math.sqrt

/**
 * A column [into] (the [column] itself by default) added or replaced with the values of the [column] [periods] rows
 * earlier (later if negative), as pandas' `shift`: null where that row is outside the data frame. The values keep
 * their class (a column of strings stays one).
 */
fun <R, C> DataFrame<R, C, *>.shift(column: C, periods: Int = 1, into: C = column): DataFrame<R, C, Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    return shifted(this, emptyList(), column, periods, into)
}

/**
 * A column [into] (the [column] itself by default) added or replaced with the difference between the number of the
 * [column] in each row and the one [periods] rows earlier (later if negative), as pandas' `diff`: a Double, null where
 * either is missing (null or NaN) or outside the data frame.
 */
fun <R, C> DataFrame<R, C, *>.diff(column: C, periods: Int = 1, into: C = column): DataFrame<R, C, Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    return differences(this, emptyList(), column, periods, into)
}

/**
 * Statistics of the numbers of a column over a moving window of [window] rows ending at each row (centred on it if
 * [center]), as pandas' `rolling`: `df.rolling(7).mean("price", into = "week")`. A row's result is null when its
 * window has fewer than [minPeriods] numbers (nulls and NaN are left out of every statistic).
 */
fun <R, C> DataFrame<R, C, *>.rolling(window: Int, minPeriods: Int = window, center: Boolean = false): Rolling<R, C> =
    Rolling(this, emptyList(), window, minPeriods, center)

/**
 * The moving-window statistics of [DataFrame.rolling] (or of [GroupBy.rolling], the windows then within each group,
 * the rows of a group in their order): each adds a Double column [into] (the column itself by default), computed when
 * first read and again after any change of the data frame.
 *
 * @author Luc Girardin
 */
class Rolling<R, C> internal constructor(
    private val dataFrame: DataFrame<R, C, *>,
    private val keys: List<C>,
    val window: Int,
    val minPeriods: Int,
    val center: Boolean,
) {
    init {
        require(window >= 1) { "window must be at least 1: $window" }
        require(minPeriods in 0..window) { "minPeriods must be from 0 to the window ($window): $minPeriods" }
    }

    /** The sum of the numbers in the window. */
    fun sum(column: C, into: C = column): DataFrame<R, C, Any?> = statistic(column, into) { SumWindow(mean = false) }

    /** The mean of the numbers in the window. */
    fun mean(column: C, into: C = column): DataFrame<R, C, Any?> = statistic(column, into) { SumWindow(mean = true) }

    /** The smallest number in the window. */
    fun min(column: C, into: C = column): DataFrame<R, C, Any?> = statistic(column, into) { ExtremeWindow(window, max = false) }

    /** The largest number in the window. */
    fun max(column: C, into: C = column): DataFrame<R, C, Any?> = statistic(column, into) { ExtremeWindow(window, max = true) }

    /** The variance of the numbers in the window, of a sample ([ddof] 1) by default; null with [ddof] numbers or fewer. */
    fun variance(column: C, into: C = column, ddof: Int = 1): DataFrame<R, C, Any?> =
        statistic(column, into) { VarianceWindow(ddof, root = false) }

    /** The standard deviation of the numbers in the window, of a sample ([ddof] 1) by default. */
    fun std(column: C, into: C = column, ddof: Int = 1): DataFrame<R, C, Any?> =
        statistic(column, into) { VarianceWindow(ddof, root = true) }

    /** The median of the numbers in the window. */
    fun median(column: C, into: C = column): DataFrame<R, C, Any?> = quantile(column, 0.5, into)

    /** The [quantile] (from 0 to 1) of the numbers in the window, interpolated linearly between two (as pandas). */
    fun quantile(column: C, quantile: Double, into: C = column): DataFrame<R, C, Any?> {
        require(quantile in 0.0..1.0) { "quantile must be from 0 to 1: $quantile" }
        return statistic(column, into) { QuantileWindow(window, quantile) }
    }

    /**
     * How many numbers are in the window: null only where the window has fewer than [minPeriods] rows, as pandas'
     * `count`, whatever their values.
     */
    fun count(column: C, into: C = column): DataFrame<R, C, Any?> = statistic(column, into, byRows = true) { SumWindow(mean = false) }

    /**
     * The [statistic] of the numbers in the window (never empty, nulls and NaN left out), computed anew for each row:
     * for what the other statistics do not cover.
     */
    fun apply(column: C, into: C = column, statistic: (DoubleArray) -> Double): DataFrame<R, C, Any?> =
        // the groups one after the other: the function given may not be safe to call from several threads
        statistic(column, into, parallel = false) { ApplyWindow(window, statistic) }

    /** The [state] of each window; the groups in chunks of rows, in [parallel] (a state for each chunk). */
    private fun statistic(column: C, into: C, byRows: Boolean = false, parallel: Boolean = true, state: () -> WindowState): DataFrame<R, C, Any?> {
        require(dataFrame.columnIndex.contains(column)) { "No column $column" }
        val window = window
        val minPeriods = minPeriods
        val center = center
        return dataFrame.withComputedColumn(into, Double::class) { df ->
            val (values, _) = df.doublesOf(column, share = true)
            val result = DoubleArray(values.size)
            val runs = runs(df.groups(keys))
            overGroups(runs.offsets, parallel) { groupsFrom, groupsTo ->
                val s = state()
                val windows = RowWindows(values, runs.rows, result, window, minPeriods, center, byRows, s)
                for (g in groupsFrom until groupsTo) {
                    val from = runs.offsets[g]
                    val m = runs.offsets[g + 1] - from
                    windows.start(from, m)
                    // not in blocks where the function given is called, which may do anything
                    if (parallel) inBlocks(0, m, ROWS_BLOCK, windows, s) else windows.rows(0, m)
                }
            }
            DoubleColumn(result, nanMask(result))
        }
    }
}

/**
 * The windows of [window] rows ending at each row of a run (centred on it if [center]), those of a block after those of
 * the block before it: the statistic of [state] of each put into [result], NaN with fewer than [minPeriods] numbers (or
 * rows, if [byRows], the statistic then the count).
 */
private class RowWindows(
    private val values: DoubleArray, private val rows: IntArray, private val result: DoubleArray,
    private val window: Int, private val minPeriods: Int, center: Boolean, private val byRows: Boolean, private val state: WindowState,
) : RowBlock {
    private val ahead = if (center) (window - 1) / 2 else 0
    private var first = 0
    private var size = 0
    private var added = 0   // the rows of the run added: [0, added)
    private var removed = 0 // the rows removed: [0, removed)

    /** The next run: the [size] rows from [first] on. */
    fun start(first: Int, size: Int) {
        this.first = first
        this.size = size
        added = 0
        removed = 0
        state.reset()
    }

    override fun rows(from: Int, to: Int) {
        val values = values
        val rows = rows
        val result = result
        val s = state
        val first = first
        val m = size
        var added = added
        var removed = removed
        // the window of the j-th row of the run: [end - window + 1, end], clipped to the run
        for (j in from until to) {
            val last = j + ahead
            val start = maxOf(0, last - window + 1)
            val end = minOf(m - 1, last)
            // out before in: the state never holds more than the window
            while (removed < start) { val v = values[rows[first + removed]]; if (!v.isNaN()) s.remove(removed, v); removed++ }
            while (added <= end) { val v = values[rows[first + added]]; if (!v.isNaN()) s.add(added, v); added++ }
            val size = end - start + 1
            result[rows[first + j]] = if ((if (byRows) size else s.count) < minPeriods) Double.NaN else if (byRows) s.count.toDouble() else s.value()
        }
        this.added = added
        this.removed = removed
    }
}

/**
 * The rows of each group, in their order: those of group g at [rows] from [offsets] g until [offsets] g + 1.
 *
 * @author Luc Girardin
 */
internal class Runs(val rows: IntArray, val offsets: IntArray)

/**
 * The groups of [offsets] (group g of the rows from offsets g until offsets g + 1) given to [work] in ranges of whole
 * groups, of about as many rows each: in parallel ([overBlocks]: its loops [inBlocks]) when [parallel] and the rows are many, each range on
 * one thread (the state of a window made once per range). One range of all the groups otherwise.
 */
internal inline fun overGroups(offsets: IntArray, parallel: Boolean = true, crossinline work: (fromGroup: Int, toGroup: Int) -> Unit) {
    val k = offsets.size - 1
    val n = offsets[k]
    val chunks = if (parallel && k > 1) joinChunks(n).coerceAtMost(k) else 1
    if (chunks <= 1) {
        work(0, k)
        return
    }
    // the first group of each range: where the rows before it reach its share of them
    val starts = IntArray(chunks + 1)
    starts[chunks] = k
    var g = 0
    for (c in 1 until chunks) {
        val target = n.toLong() * c / chunks
        while (g < k && offsets[g] < target) g++
        starts[c] = g
    }
    overBlocks(chunks, chunks) { _, from, to -> for (c in from until to) if (starts[c] < starts[c + 1]) work(starts[c], starts[c + 1]) }
}

/**
 * The rows of each of the [groups], in their order: a counting sort, in chunks in parallel (each its own counts, then its
 * rows where those of the chunks before it end) unless the groups are too many for counts of all of them in each chunk.
 */
internal fun runs(groups: Groups): Runs {
    val k = groups.count
    val codes = groups.codes
    val n = codes.size
    val offsets = IntArray(k + 1)
    val rows = IntArray(n)
    val chunks = joinChunks(n)
    if (k == 1) {
        overRows(n, chunks) { from, to -> for (i in from until to) rows[i] = i }
        offsets[1] = n
        return Runs(rows, offsets)
    }
    if (chunks > 1 && k.toLong() * chunks <= n) {
        val at = overBlocks(n, chunks) { _, from, to ->
            IntArray(k).also { counts -> inBlocks(from, to) { a, b -> for (i in a until b) counts[codes[i]]++ } }
        }
        for (counts in at) for (g in 0 until k) offsets[g + 1] += counts[g]
        for (g in 1..k) offsets[g] += offsets[g - 1]
        startsByChunk(at, offsets, k)
        overBlocks(n, chunks) { c, from, to ->
            val next = at[c]
            inBlocks(from, to) { a, b -> for (i in a until b) rows[next[codes[i]]++] = i }
        }
        return Runs(rows, offsets)
    }
    for (g in codes) offsets[g + 1]++
    for (g in 1..k) offsets[g] += offsets[g - 1]
    val fill = offsets.copyOf()
    for (i in codes.indices) rows[fill[codes[i]]++] = i
    return Runs(rows, offsets)
}

/**
 * [each] of the rows of the [runs], in chunks in parallel, with the row [periods] rows earlier in its run (later if
 * negative), -1 where there is none.
 */
private inline fun overEarlier(runs: Runs, periods: Int, crossinline each: (row: Int, earlier: Int) -> Unit) {
    val rows = runs.rows
    val offsets = runs.offsets
    val n = rows.size
    overBlocks(n, joinChunks(n)) { _, from, to ->
        // the run of the first position: the last that starts at it or before it, and is not empty
        var low = 0
        var high = offsets.size - 1
        while (low < high) { val mid = (low + high) ushr 1; if (offsets[mid + 1] <= from) low = mid + 1 else high = mid }
        val run = intArrayOf(low)
        inBlocks(from, to) { a, b ->
            var g = run[0]
            var p = a
            while (p < b) {
                while (offsets[g + 1] <= p) g++
                val start = offsets[g]
                val end = offsets[g + 1]
                val stop = minOf(b, end)
                // the positions whose row [periods] rows earlier is in the run
                val first = (start.toLong() + periods).coerceIn(p.toLong(), stop.toLong()).toInt()
                val last = (end.toLong() + periods).coerceIn(first.toLong(), stop.toLong()).toInt()
                while (p < first) each(rows[p++], -1)
                while (p < last) { each(rows[p], rows[p - periods]); p++ }
                while (p < stop) each(rows[p++], -1)
            }
            run[0] = g
        }
    }
}

/** The address of the row [periods] rows earlier within its run (group) for each row, -1 where none. */
internal fun shiftedAddresses(runs: Runs, n: Int, periods: Int): IntArray {
    val addresses = IntArray(n)
    overEarlier(runs, periods) { row, earlier -> addresses[row] = earlier }
    return addresses
}

internal fun <R, C> shifted(dataFrame: DataFrame<R, C, *>, keys: List<C>, column: C, periods: Int, into: C): DataFrame<R, C, Any?> =
    dataFrame.withComputedColumn(into, dataFrame.getColumnClass(column)) { df ->
        val slice = df.columnSlice(column) ?: ColumnSlice(dataColumnOf(df.getColumnClass(column), df.readValues(column).toList()), null)
        slice.remap(shiftedAddresses(runs(df.groups(keys)), df.rowCount, periods)).toDataColumn()
    }

internal fun <R, C> differences(dataFrame: DataFrame<R, C, *>, keys: List<C>, column: C, periods: Int, into: C): DataFrame<R, C, Any?> =
    dataFrame.withComputedColumn(into, Double::class) { df ->
        val (values, _) = df.doublesOf(column, share = true)
        val result = DoubleArray(values.size)
        overEarlier(runs(df.groups(keys)), periods) { row, earlier -> result[row] = if (earlier < 0) Double.NaN else values[row] - values[earlier] }
        DoubleColumn(result, nanMask(result))
    }

/**
 * The numbers of a moving window, added and removed in the order of the rows (the [index] in the run).
 *
 * @author Luc Girardin
 */
internal abstract class WindowState {
    var count = 0
        protected set

    abstract fun add(index: Int, value: Double)
    abstract fun remove(index: Int, value: Double)
    abstract fun value(): Double
    abstract fun reset()
}

/**
 * A running sum (compensated, Kahan–Babuška), or mean.
 *
 * @author Luc Girardin
 */
internal class SumWindow(private val mean: Boolean) : WindowState() {
    private var sum = 0.0
    private var compensation = 0.0

    private fun accumulate(x: Double) {
        val t = sum + x
        compensation += if (kotlin.math.abs(sum) >= kotlin.math.abs(x)) (sum - t) + x else (x - t) + sum
        sum = t
    }

    override fun add(index: Int, value: Double) { count++; accumulate(value) }
    override fun remove(index: Int, value: Double) { count--; accumulate(-value); if (count == 0) { sum = 0.0; compensation = 0.0 } }
    override fun value(): Double = (sum + compensation).let { if (mean) it / count else it } // an empty mean: NaN, so null
    override fun reset() { count = 0; sum = 0.0; compensation = 0.0 }
}

/**
 * Welford's mean and sum of squared deviations, values added and removed.
 *
 * @author Luc Girardin
 */
internal class VarianceWindow(private val ddof: Int, private val root: Boolean) : WindowState() {
    private var mean = 0.0
    private var m2 = 0.0

    override fun add(index: Int, value: Double) {
        count++
        val d = value - mean
        mean += d / count
        m2 += d * (value - mean)
    }

    override fun remove(index: Int, value: Double) {
        count--
        if (count == 0) { mean = 0.0; m2 = 0.0; return }
        val d = value - mean
        mean -= d / count
        m2 -= d * (value - mean)
        if (m2 < 0) m2 = 0.0
    }

    override fun value(): Double {
        if (count <= ddof) return Double.NaN
        val v = m2 / (count - ddof)
        return if (root) sqrt(v) else v
    }

    override fun reset() { count = 0; mean = 0.0; m2 = 0.0 }
}

/**
 * The smallest or the largest number, from a monotonic queue of the indices (each row added and removed once).
 *
 * @author Luc Girardin
 */
internal class ExtremeWindow(window: Int, private val max: Boolean) : WindowState() {
    private val indices = IntArray(window + 1)
    private val values = DoubleArray(window + 1)
    private var head = 0
    private var size = 0

    private fun at(k: Int) = (head + k) % indices.size

    override fun add(index: Int, value: Double) {
        count++
        while (size > 0) {
            val last = values[at(size - 1)]
            if (if (max) last <= value else last >= value) size-- else break
        }
        indices[at(size)] = index
        values[at(size)] = value
        size++
    }

    override fun remove(index: Int, value: Double) {
        count--
        if (size > 0 && indices[head] == index) { head = (head + 1) % indices.size; size-- }
    }

    override fun value(): Double = if (size == 0) Double.NaN else values[head]
    override fun reset() { count = 0; head = 0; size = 0 }
}

/**
 * The numbers of the window kept sorted: a quantile read from them.
 *
 * @author Luc Girardin
 */
internal class QuantileWindow(window: Int, private val q: Double) : WindowState() {
    private val sorted = DoubleArray(window)

    private fun position(value: Double): Int {
        var lo = 0
        var hi = count
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (sorted[mid] < value) lo = mid + 1 else hi = mid }
        return lo
    }

    override fun add(index: Int, value: Double) {
        val p = position(value)
        sorted.copyInto(sorted, p + 1, p, count)
        sorted[p] = value
        count++
    }

    override fun remove(index: Int, value: Double) {
        val p = position(value)
        sorted.copyInto(sorted, p, p + 1, count)
        count--
    }

    override fun value(): Double {
        if (count == 0) return Double.NaN
        val h = q * (count - 1)
        val lo = h.toInt()
        return if (lo + 1 >= count) sorted[lo] else sorted[lo] + (h - lo) * (sorted[lo + 1] - sorted[lo])
    }

    override fun reset() { count = 0 }
}

/**
 * The numbers of the window in a ring, in their order, given to a function of them.
 *
 * @author Luc Girardin
 */
internal class ApplyWindow(window: Int, private val statistic: (DoubleArray) -> Double) : WindowState() {
    private val ring = DoubleArray(window)
    private var head = 0

    override fun add(index: Int, value: Double) { ring[(head + count) % ring.size] = value; count++ }
    override fun remove(index: Int, value: Double) { head = (head + 1) % ring.size; count-- }
    override fun value(): Double = if (count == 0) Double.NaN else statistic(DoubleArray(count) { ring[(head + it) % ring.size] })
    override fun reset() { count = 0; head = 0 }
}
