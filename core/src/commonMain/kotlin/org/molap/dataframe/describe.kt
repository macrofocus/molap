/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.collection.UniversalComparator
import org.molap.index.IntegerRangeUniqueIndex
import kotlin.math.floor
import kotlin.math.sqrt

/*
 * Descriptive statistics, after Kotlin DataFrame's describe, valueCounts, percentile, cumSum, corr and rank.
 */

/**
 * A row per column of the data frame: its name, class, number of values, of distinct values and of nulls, its most
 * frequent value and how often it occurs; for the numbers, their mean, standard deviation, smallest, quartiles and
 * largest (null for the others). As Kotlin DataFrame's describe().
 */
fun <C> DataFrame<*, C, *>.describe(): ColumnStoreDataFrame<Int, String> = describe(distinctNumbers = true)

/**
 * As [describe], but with [distinctNumbers] false the columns of numbers have no distinct values, most frequent value
 * nor its frequency ("unique", "top" and "freq" null), as pandas' describe: their quartiles selected, not sorted, so in
 * linear time. The other columns as [describe].
 */
fun <C> DataFrame<*, C, *>.describe(distinctNumbers: Boolean): ColumnStoreDataFrame<Int, String> {
    val builder = ColumnStoreBuilder(
        "name" to String::class, "type" to String::class, "count" to Int::class, "unique" to Int::class, "nulls" to Int::class,
        "top" to Any::class, "freq" to Int::class, "mean" to Double::class, "std" to Double::class, "min" to Double::class,
        "p25" to Double::class, "median" to Double::class, "p75" to Double::class, "max" to Double::class,
    )
    // the row of each column on its own, in parallel for a column store (immutable, read from several threads at once)
    val columns = columns().toList()
    val rows = if (this is ColumnStoreDataFrame<*, *> && columns.size > 1 && ParallelGroups.worth(rowCount)) columns.mapInParallel { describeRow(it, distinctNumbers) }
    else columns.map { describeRow(it, distinctNumbers) }
    for (row in rows) builder.addRow(*row)
    return builder.build()
}

/** The row of [describe] of the [column]. */
private fun <C> DataFrame<*, C, *>.describeRow(column: C, distinctNumbers: Boolean): Array<Any?> {
    val name = getColumnName(column) ?: column.toString()
    val type = getColumnClass(column).simpleName
    if (!distinctNumbers && getColumnClass(column) in ColumnSlice.NUMERIC) {
        val values = DoubleArray(rowCount)
        val count = numbersOf(column, values)
        return arrayOf(name, type, count, null, rowCount - count, null, null, *summaryOfNumbers(values, count))
    }
    val slice = columnSlice(column)
    // numbers held unboxed: sorted as keys (a radix sort), the distinct values and their counts read from the runs
    val numbers = slice?.let { describeNumbers(it) }
    if (numbers != null) {
        val sorted = numbers.sorted
        return arrayOf(
            name, type, sorted.size, numbers.unique, rowCount - sorted.size, numbers.top, if (numbers.top == null) null else numbers.freq,
            sorted.takeIf { it.isNotEmpty() }?.let { meanOfSorted(it) }, standardDeviation(sorted), sorted.firstOrNull(),
            percentileOfSorted(sorted, 25.0), percentileOfSorted(sorted, 50.0), percentileOfSorted(sorted, 75.0), sorted.lastOrNull(),
        )
    }
    var nulls = 0
    var top: Any? = null
    var freq = 0
    var unique = 0
    val dictionary = slice?.column as? DictionaryColumn<*>
    if (dictionary != null) {
        // counted by code, the most frequent the first to appear among equal counts (as the groups' order)
        val counts = IntArray(dictionary.dictionary.size)
        val firsts = noRows(counts.size)
        val codes = dictionary.codes
        val addresses = slice.addresses
        val missing = IntArray(1)
        inBlocks(0, slice.size) { from, to ->
            var none = 0
            for (i in from until to) {
                val a = if (addresses == null) i else addresses[i]
                val code = if (a < 0) -1 else codes[a]
                if (code < 0) none++ else if (counts[code]++ == 0) firsts[code] = i
            }
            missing[0] += none
        }
        nulls = missing[0]
        unique = counts.count { it > 0 }
        var first = -1
        for (code in counts.indices) {
            if (counts[code] > freq || (counts[code] == freq && freq > 0 && firsts[code] < first)) {
                freq = counts[code]; first = firsts[code]; top = dictionary.dictionary[code]
            }
        }
    } else {
        // the distinct values coded (the kernels of groupBy): their counts, the most frequent
        val groups = groups(listOf(column))
        val counts = IntArray(groups.count)
        for (g in groups.codes) counts[g]++
        val firsts = columnAt(column, groups.firsts)
        for (g in 0 until groups.count) {
            val v = firsts[g]
            if (v == null) { nulls = counts[g]; continue }
            unique++
            if (counts[g] > freq) { top = v; freq = counts[g] }
        }
    }
    val numeric = getColumnClass(column) in ColumnSlice.NUMERIC
    val sorted = if (numeric) {
        val (values, missing) = doublesOf(column)
        (if (missing == null) values.copyOf() else values.filterIndexed { i, _ -> !missing[i] }.toDoubleArray()).also { it.sort() }
    } else null
    return arrayOf(
        name, type, rowCount - nulls, unique, nulls,
        top, if (top == null) null else freq,
        sorted?.takeIf { it.isNotEmpty() }?.let { meanOfSorted(it) },
        sorted?.let { standardDeviation(it) },
        sorted?.firstOrNull(),
        sorted?.let { percentileOfSorted(it, 25.0) },
        sorted?.let { percentileOfSorted(it, 50.0) },
        sorted?.let { percentileOfSorted(it, 75.0) },
        sorted?.lastOrNull(),
    )
}

/** The numbers of a column not null, [sorted] (NaN last), how many distinct, the most frequent ([top]) and how often. */
private class DescribedNumbers(val sorted: DoubleArray, val unique: Int, val top: Any?, val freq: Int)

/**
 * The numbers of the [slice] if held unboxed (doubles, ints, longs), else null: as describe found them from the groups
 * of the values (equal as Double.equals: -0.0 and 0.0 apart, NaNs together) and a sort of the doubles, from keys in the
 * order of both sorted once by a radix sort.
 */
private fun describeNumbers(slice: ColumnSlice): DescribedNumbers? {
    val c = slice.column
    if (c !is DoubleColumn && c !is IntColumn && c !is LongColumn) return null
    val n = slice.size
    val keys = LongArray(n)
    val m: Int
    // the key of each number, in the order of the rows; for longs and ints their value with the sign flipped
    val whole = slice.addresses == null && when (c) { is DoubleColumn -> c.nulls == null; is IntColumn -> c.nulls == null; else -> (c as LongColumn).nulls == null }
    if (whole) {
        overChunks(n, doubleChunks(n)) { _, from, to ->
            inLaneBlocks(from, to) { a, b ->
                when (c) {
                    is DoubleColumn -> keysOfDoubles(c.values, keys, a, b)
                    is IntColumn -> keysOfInts(c.values, keys, a, b)
                    else -> keysOfLongs((c as LongColumn).values, keys, a, b)
                }
            }
        }
        m = n
    } else {
        val at = IntArray(1)
        inBlocks(0, n) { from, to ->
            var k = at[0]
            for (i in from until to) {
                val a = slice.address(i)
                if (a < 0 || c.isNull(a)) continue
                keys[k++] = when (c) {
                    is DoubleColumn -> sortableBits(c.values[a])
                    is IntColumn -> c.values[a].toLong() xor Long.MIN_VALUE
                    else -> (c as LongColumn).values[a] xor Long.MIN_VALUE
                }
            }
            at[0] = k
        }
        m = at[0]
    }
    val inOrder = if (m == n) keys else keys.copyOf(m)
    val sortedKeys = sortKeys(inOrder)
    fun valueOf(key: Long): Any = when (c) {
        is DoubleColumn -> Double.fromBits(if (key < 0) key and Long.MAX_VALUE else key.inv())
        is IntColumn -> (key xor Long.MIN_VALUE).toInt()
        else -> key xor Long.MIN_VALUE
    }
    // the runs of equal keys: the distinct values and their counts, in chunks (in parallel where [overChunks] is) each
    // of the runs that begin in it; the first longest run the first of a chunk's longest runs of that length
    var unique = 0
    var freq = 0
    var tied = 0
    var topKey = 0L
    for (runs in overChunks(m, doubleChunks(m)) { _, from, to -> runsOf(sortedKeys, from, to) }) {
        unique += runs.unique
        if (runs.freq > freq) { freq = runs.freq; tied = runs.tied; topKey = runs.topKey } else if (runs.freq == freq) tied += runs.tied
    }
    // the most frequent: among equal counts the first to appear in the rows
    val top: Any? = when {
        m == 0 -> null
        tied == 1 -> valueOf(topKey)
        tied == unique -> valueOf(inOrder[0])
        else -> {
            // the keys of the runs of that length, the longest: where one ends, the key as many before is the same
            val candidates = LongIntMap(tied)
            val longest = freq
            inBlocks(longest, m + 1) { from, to ->
                for (end in from until to) {
                    val key = sortedKeys[end - 1]
                    if (sortedKeys[end - longest] == key && (end == m || sortedKeys[end] != key)) candidates.getOrPut(key, 1)
                }
            }
            valueOf(inOrder.first { candidates.get(it) >= 0 })
        }
    }
    val sorted = DoubleArray(m)
    overChunks(m, doubleChunks(m)) { _, from, to ->
        inLaneBlocks(from, to) { a, b -> if (c is DoubleColumn) doublesOfKeys(sortedKeys, sorted, a, b) else wholeNumbersOfKeys(sortedKeys, sorted, a, b) }
    }
    return DescribedNumbers(sorted, unique, top, freq)
}

private fun keysOfDoubles(values: DoubleArray, keys: LongArray, from: Int, to: Int) { for (i in from until to) keys[i] = sortableBits(values[i]) }

private fun keysOfInts(values: IntArray, keys: LongArray, from: Int, to: Int) { for (i in from until to) keys[i] = values[i].toLong() xor Long.MIN_VALUE }

private fun keysOfLongs(values: LongArray, keys: LongArray, from: Int, to: Int) { for (i in from until to) keys[i] = values[i] xor Long.MIN_VALUE }

private fun doublesOfKeys(keys: LongArray, values: DoubleArray, from: Int, to: Int) {
    for (k in from until to) { val key = keys[k]; values[k] = Double.fromBits(if (key < 0) key and Long.MAX_VALUE else key.inv()) }
}

private fun wholeNumbersOfKeys(keys: LongArray, values: DoubleArray, from: Int, to: Int) {
    for (k in from until to) values[k] = (keys[k] xor Long.MIN_VALUE).toDouble()
}

/** Of the runs of equal [keys] (sorted) of a chunk: how many, the longest, how many as long, the key of the first of them. */
private class KeyRuns(private val keys: LongArray) {
    var unique = 0
        private set
    var freq = 0
        private set
    var tied = 0
        private set
    var topKey = 0L
        private set

    /** Where the run begun last starts, -1 if none has begun. */
    private var start = -1

    /** The runs that begin from [from] until [to], the one begun before them ended. In blocks, one after the other. */
    fun scan(from: Int, to: Int) {
        for (i in from until to) if (i == 0 || keys[i] != keys[i - 1]) begin(i)
    }

    private fun begin(at: Int) {
        end(at)
        start = at
        unique++
    }

    /** Ends the run begun last, before [at]. */
    fun end(at: Int) {
        if (start < 0) return
        val count = at - start
        if (count > freq) { freq = count; tied = 1; topKey = keys[start] } else if (count == freq) tied++
        start = -1
    }

    val open: Boolean get() = start >= 0
}

/** The runs of equal [keys] that begin from [from] until [to] (one begun before is of the chunk before). */
private fun runsOf(keys: LongArray, from: Int, to: Int): KeyRuns {
    val runs = KeyRuns(keys)
    inLaneBlocks(from, to) { a, b -> runs.scan(a, b) }
    if (runs.open) {
        // to the end of the last run, past the end of the chunk if need be: the first key that is not the same, all of
        // those after it
        var end = to
        var high = keys.size
        while (end < high) { val middle = (end + high) ushr 1; if (keys[middle] == keys[to - 1]) end = middle + 1 else high = middle }
        runs.end(end)
    }
    return runs
}

/**
 * The distinct values of the [column] and how many rows have each (in the column "count"), most frequent first (in
 * the order they first appear among equal counts); nulls left out unless [dropNull] is false.
 */
fun <C> DataFrame<*, C, *>.valueCounts(column: C, dropNull: Boolean = true): ColumnStoreDataFrame<Int, Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    val groups = groups(listOf(column))
    val counts = rowCounts(groups)
    // the value of each group read from its first row (the column not read whole, nor boxed, when it gives a slice)
    val slice = columnSlice(column)
    val firsts: Array<Any?> = if (slice != null) Array(groups.count) { slice[groups.firsts[it]] } else readValues(column).let { v -> Array(groups.count) { v[groups.firsts[it]] } }
    val order = (0 until groups.count).filter { !dropNull || firsts[it] != null }.sortedByDescending { counts[it] }
    @Suppress("UNCHECKED_CAST")
    return ColumnStoreDataFrame(
        IntegerRangeUniqueIndex(0, order.size - 1),
        listOf(
            (column as Any?) to DataColumnBuilder(getColumnClass(column), order.size, lenient = true).apply { for (g in order) add(firsts[g]) }.build(),
            "count" to IntColumn(IntArray(order.size) { counts[order[it]] }),
        ),
    )
}

/**
 * The [percentile] (from 0 to 100) of the numbers of the [column], interpolated linearly between the two nearest
 * (as R's type 7 and NumPy's default); null if none.
 */
fun <C> DataFrame<*, C, *>.percentile(column: C, percentile: Double): Double? {
    require(percentile in 0.0..100.0) { "A percentile is from 0 to 100: $percentile" }
    // selected, not sorted: as of the sorted numbers (NaN last)
    val numbers = DoubleArray(rowCount)
    val n = numbersOf(column, numbers)
    return percentileOf(numbers, 0, n, percentile)
}

/** The values of the [column] not null put first in [into] (of its row count), as doubles ([doublesOf]); how many. */
private fun <C> DataFrame<*, C, *>.numbersOf(column: C, into: DoubleArray): Int {
    val (values, nulls) = doublesOf(column)
    if (nulls == null) {
        values.copyInto(into)
        return values.size
    }
    var n = 0
    for (i in values.indices) if (!nulls[i]) into[n++] = values[i]
    return n
}

internal fun percentileOfSorted(sorted: DoubleArray, percentile: Double): Double? {
    if (sorted.isEmpty()) return null
    val position = (sorted.size - 1) * percentile / 100.0
    val low = floor(position).toInt()
    val high = minOf(low + 1, sorted.size - 1)
    return sorted[low] + (sorted[high] - sorted[low]) * (position - low)
}

/**
 * The mean, standard deviation, smallest, quartiles and largest of values[0 until n], as [describe] gives them from
 * the sorted numbers (NaN last, -0.0 before 0.0), found without sorting: the quartiles selected ([percentileOf], which
 * reorders the values).
 */
private fun summaryOfNumbers(values: DoubleArray, n: Int): Array<Any?> {
    if (n == 0) return arrayOfNulls(7)
    var sum = 0.0
    var min = values[0]
    var max = values[0]
    for (i in 0 until n) {
        val v = values[i]
        sum += v
        // as the order of the sort: NaN the largest, -0.0 before 0.0
        if (v.compareTo(min) < 0) min = v
        if (v.compareTo(max) > 0) max = v
    }
    val mean = sum / n
    val std = if (n < 2) null else {
        var squares = 0.0
        for (i in 0 until n) { val d = values[i] - mean; squares += d * d }
        sqrt(squares / (n - 1))
    }
    return arrayOf(mean, std, min, percentileOf(values, 0, n, 25.0), percentileOf(values, 0, n, 50.0), percentileOf(values, 0, n, 75.0), max)
}

/**
 * The mean of the [sorted] numbers (not empty): added one after the other, as Kotlin DataFrame's, but for many in
 * chunks (in parallel where [overChunks] is), each in four lanes, as [mean].
 */
private fun meanOfSorted(sorted: DoubleArray): Double {
    val n = sorted.size
    if (!ParallelGroups.worth(n)) return sorted.average()
    return overChunks(n, doubleChunks(n)) { _, from, to -> sumOfLanes(sorted, from, to) }.sum() / n
}

private fun standardDeviation(values: DoubleArray): Double? {
    if (values.size < 2) return null
    val mean = meanOfSorted(values)
    val n = values.size
    if (ParallelGroups.worth(n)) return sqrt(overChunks(n, doubleChunks(n)) { _, from, to -> squaresOfLanes(values, from, to, mean) }.sum() / (n - 1))
    var squares = 0.0
    for (v in values) squares += (v - mean) * (v - mean)
    return sqrt(squares / (values.size - 1))
}

/**
 * A column [into] added (or replaced) with the cumulative sums of the numbers of the [column], in the order of the
 * rows (nulls left null, not adding to the sum unless [skipNull] is false, which makes the sums after them null).
 */
fun <R, C> DataFrame<R, C, *>.cumSum(column: C, into: C, skipNull: Boolean = true): DataFrame<R, C, Any?> =
    withComputedColumn(into, Double::class) { df ->
        val (values, nulls) = df.doublesOf(column, share = true)
        val sums = DoubleArray(values.size)
        val before = DoubleArray(1)
        if (nulls == null) {
            inBlocks(0, sums.size) { from, to ->
                var sum = before[0]
                for (i in from until to) { sum += values[i]; sums[i] = sum }
                before[0] = sum
            }
            DoubleColumn(sums, null)
        } else {
            // the sums broken off at the first null, unless skipped
            val end = if (skipNull) sums.size else nulls.indexOf(true).let { if (it < 0) sums.size else it }
            val mask = BooleanArray(sums.size)
            inBlocks(0, sums.size) { from, to ->
                var sum = before[0]
                for (i in from until to) if (i >= end || nulls[i]) mask[i] = true else { sum += values[i]; sums[i] = sum }
                before[0] = sum
            }
            DoubleColumn(sums, flagMask(mask))
        }
    }

/**
 * A column [into] added (or replaced) with the rank of the value of the [column] in each row, from 1, equal values
 * given the mean of their ranks (as a statistic's "average" ranks), nulls null; values compared as by [sortBy].
 */
fun <R, C> DataFrame<R, C, *>.rank(column: C, into: C, descending: Boolean = false): DataFrame<R, C, Any?> =
    withComputedColumn(into, Double::class) { df ->
        val n = df.rowCount
        val order = df.sortedAddresses(listOf(column), listOf(descending), listOf(false))
        val values = df.readValues(column)
        val ranks = DoubleArray(n)
        val comparator = UniversalComparator()
        var i = 0
        while (i < n) {
            if (values[order[i]] == null) { i++; continue }
            var j = i
            while (j + 1 < n && values[order[j + 1]] != null && comparator.compare(values[order[j + 1]], values[order[i]]) == 0) j++
            val rank = (i + j) / 2.0 + 1
            for (k in i..j) ranks[order[k]] = rank
            i = j + 1
        }
        DoubleColumn(ranks, NullMask.of(n) { values[it] == null })
    }

/**
 * The correlations (Pearson's) of the numeric [columns] (all numeric ones if none), pair by pair over the rows where
 * both have a number: a row and a column per column, the first column, "column", naming the row.
 */
fun <C> DataFrame<*, C, *>.corr(vararg columns: C): ColumnStoreDataFrame<Int, Any?> {
    val chosen = if (columns.isEmpty()) columns().filter { getColumnClass(it) in ColumnSlice.NUMERIC } else columns.asList()
    val data = chosen.map { doublesOf(it, share = true) }
    fun correlation(a: Int, b: Int): Double {
        val (x, nx) = data[a]
        val (y, ny) = data[b]
        // the number of rows with both, then the sums of x, y, x², y² and xy, of each chunk
        val parts = overBlocks(x.size, doubleChunks(x.size)) { _, from, to ->
            val sums = DoubleArray(6)
            if (nx == null && ny == null) inBlocks(from, to) { f, t -> addProducts(x, y, f, t, sums) }
            else inBlocks(from, to) { f, t -> addProducts(x, y, nx, ny, f, t, sums) }
            sums
        }
        val sums = parts[0]
        for (c in 1 until parts.size) for (s in sums.indices) sums[s] += parts[c][s]
        val (n, sx, sy, sxx, syy) = sums
        val cov = sums[5] - sx * sy / n
        return cov / sqrt((sxx - sx * sx / n) * (syy - sy * sy / n))
    }
    val k = chosen.size
    // that of two columns is the same in either order
    val of = Array(k) { a -> DoubleArray(k) { b -> if (b < a) 0.0 else correlation(a, b) } }
    @Suppress("UNCHECKED_CAST")
    val result: List<Pair<Any?, DataColumn<*>>> =
        listOf<Pair<Any?, DataColumn<*>>>("column" to dataColumnOf(String::class, chosen.map { getColumnName(it) ?: it.toString() })) +
            chosen.indices.map { b -> (chosen[b] as Any?) to DoubleColumn(DoubleArray(k) { a -> of[minOf(a, b)][maxOf(a, b)] }) }
    return ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, k - 1), result)
}

/** Adds to [sums] the number of the rows from [from] until [to], and their sums of x, y, x², y² and xy. */
private fun addProducts(x: DoubleArray, y: DoubleArray, from: Int, to: Int, sums: DoubleArray) {
    var sx = 0.0; var sy = 0.0; var sxx = 0.0; var syy = 0.0; var sxy = 0.0
    for (i in from until to) { val a = x[i]; val b = y[i]; sx += a; sy += b; sxx += a * a; syy += b * b; sxy += a * b }
    sums[0] += (to - from).toDouble(); sums[1] += sx; sums[2] += sy; sums[3] += sxx; sums[4] += syy; sums[5] += sxy
}

/** As the other, of the rows with both numbers. */
private fun addProducts(x: DoubleArray, y: DoubleArray, nx: BooleanArray?, ny: BooleanArray?, from: Int, to: Int, sums: DoubleArray) {
    var n = 0
    var sx = 0.0; var sy = 0.0; var sxx = 0.0; var syy = 0.0; var sxy = 0.0
    for (i in from until to) {
        if ((nx != null && nx[i]) || (ny != null && ny[i])) continue
        val a = x[i]; val b = y[i]
        n++; sx += a; sy += b; sxx += a * a; syy += b * b; sxy += a * b
    }
    sums[0] += n.toDouble(); sums[1] += sx; sums[2] += sy; sums[3] += sxx; sums[4] += syy; sums[5] += sxy
}

/** The sum of the numbers [selector] gives for the rows (nulls left out), as Kotlin DataFrame's sumOf. */
inline fun <R, C> DataFrame<R, C, *>.sumOf(selector: (DataRow<R, C>) -> Number?): Double {
    var sum = 0.0
    for (row in rows()) selector(DataRow(this, row))?.let { sum += it.toDouble() }
    return sum
}

/** The mean of the numbers [selector] gives for the rows (nulls left out), NaN if none. */
inline fun <R, C> DataFrame<R, C, *>.meanOf(selector: (DataRow<R, C>) -> Number?): Double {
    var sum = 0.0
    var n = 0
    for (row in rows()) selector(DataRow(this, row))?.let { sum += it.toDouble(); n++ }
    return if (n == 0) Double.NaN else sum / n
}

/** The smallest of the values [selector] gives for the rows (nulls left out), null if none. */
inline fun <R, C, T : Comparable<T>> DataFrame<R, C, *>.minOf(selector: (DataRow<R, C>) -> T?): T? {
    var best: T? = null
    for (row in rows()) selector(DataRow(this, row))?.let { if (best == null || it < best) best = it }
    return best
}

/** The largest of the values [selector] gives for the rows (nulls left out), null if none. */
inline fun <R, C, T : Comparable<T>> DataFrame<R, C, *>.maxOf(selector: (DataRow<R, C>) -> T?): T? {
    var best: T? = null
    for (row in rows()) selector(DataRow(this, row))?.let { if (best == null || it > best) best = it }
    return best
}
