/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.UniqueIndex

/*
 * The statistics of a row across some of its columns, after Kotlin DataFrame's rowSum, rowMean, rowMin, rowMax,
 * rowStd, rowMedian and rowPercentile:`df.add("total") { it.rowSum("q1", "q2", "q3", "q4") }`. They take the numbers of the columns
 * named, or of every numeric column of the data frame if none is; nulls and other values are left out, NaN counts as a
 * number (as in the statistics of a column).
 */

/** The sum of the numbers of the [columns] (every numeric column if none) in this row, 0 if none. */
fun <R, C> DataRow<R, C>.rowSum(vararg columns: C): Double {
    var sum = 0.0
    forEachNumber(columns) { sum += it }
    return sum
}

/** The mean of the numbers of the [columns] (every numeric column if none) in this row, NaN if none. */
fun <R, C> DataRow<R, C>.rowMean(vararg columns: C): Double {
    var sum = 0.0
    var count = 0
    forEachNumber(columns) { sum += it; count++ }
    return if (count == 0) Double.NaN else sum / count
}

/** The smallest number of the [columns] (every numeric column if none) in this row, null if none, NaN if one is NaN. */
fun <R, C> DataRow<R, C>.rowMin(vararg columns: C): Double? = numbers(columns).let { if (it.isEmpty()) null else it.min() }

/** The largest number of the [columns] (every numeric column if none) in this row, null if none, NaN if one is NaN. */
fun <R, C> DataRow<R, C>.rowMax(vararg columns: C): Double? = numbers(columns).let { if (it.isEmpty()) null else it.max() }

/**
 * The median of the numbers of the [columns] (every numeric column if none) in this row, the mean of the two middle
 * ones for an even count; null if none.
 */
fun <R, C> DataRow<R, C>.rowMedian(vararg columns: C): Double? {
    val values = numbers(columns)
    if (values.isEmpty()) return null
    values.sort()
    val middle = values.size / 2
    return if (values.size % 2 == 1) values[middle] else (values[middle - 1] + values[middle]) / 2
}

/**
 * The [percentile] (from 0 to 100) of the numbers of the [columns] (every numeric column if none) in this row,
 * interpolated linearly between the two nearest (as [percentile] of a column); null if none.
 */
fun <R, C> DataRow<R, C>.rowPercentile(percentile: Double, vararg columns: C): Double? {
    require(percentile in 0.0..100.0) { "A percentile is from 0 to 100: $percentile" }
    val values = numbers(columns)
    values.sort()
    return percentileOfSorted(values, percentile)
}

/**
 * The standard deviation of the numbers of the [columns] (every numeric column if none) in this row, their squared
 * deviations divided by n - [ddof] (of a sample by default), NaN for [ddof] numbers or fewer.
 */
fun <R, C> DataRow<R, C>.rowStd(vararg columns: C, ddof: Int = 1): Double {
    val values = numbers(columns)
    if (values.size <= ddof) return Double.NaN
    val mean = values.average()
    var squares = 0.0
    for (v in values) squares += (v - mean) * (v - mean)
    return kotlin.math.sqrt(squares / (values.size - ddof))
}

// ---------------------------------------------------------------------------------------------------------------------
// The same statistics of every row at once, a column at a time: df.rowSum("total", "q1", "q2"), as
// df.add("total") { it.rowSum("q1", "q2") } but without a row object nor a boxed value per row

/**
 * A column [into] added (or replaced) with the sum of the numbers of the [columns] (every numeric column if none) in
 * each row, 0 if none: as `add(into) { it.rowSum(*columns) }`, computed for all the rows at once, a column at a time
 * (the sums the same, added in the same order). A view, computed again after a change of the data frame.
 */
fun <R, C> DataFrame<R, C, *>.rowSum(into: C, vararg columns: C): DataFrame<R, C, Any?> =
    rowStatistic(into, columns) { df, chosen ->
        val sums = DoubleArray(df.rowCount)
        for (column in chosen) df.forEachRowNumber(column) { i, v -> sums[i] += v }
        DoubleColumn(sums)
    }

/** A column [into] added with the mean of the numbers of the [columns] (every numeric column if none) in each row, NaN if none (see [rowSum]). */
fun <R, C> DataFrame<R, C, *>.rowMean(into: C, vararg columns: C): DataFrame<R, C, Any?> =
    rowStatistic(into, columns) { df, chosen ->
        val n = df.rowCount
        val sums = DoubleArray(n)
        val counts = IntArray(n)
        for (column in chosen) df.forEachRowNumber(column) { i, v -> sums[i] += v; counts[i]++ }
        DoubleColumn(DoubleArray(n) { if (counts[it] == 0) Double.NaN else sums[it] / counts[it] })
    }

/** A column [into] added with the smallest number of the [columns] (every numeric column if none) in each row, null if none, NaN if one is NaN (see [rowSum]). */
fun <R, C> DataFrame<R, C, *>.rowMin(into: C, vararg columns: C): DataFrame<R, C, Any?> = rowExtreme(into, columns, largest = false)

/** A column [into] added with the largest number of the [columns] (every numeric column if none) in each row, null if none, NaN if one is NaN (see [rowSum]). */
fun <R, C> DataFrame<R, C, *>.rowMax(into: C, vararg columns: C): DataFrame<R, C, Any?> = rowExtreme(into, columns, largest = true)

private fun <R, C> DataFrame<R, C, *>.rowExtreme(into: C, columns: Array<out C>, largest: Boolean): DataFrame<R, C, Any?> =
    rowStatistic(into, columns) { df, chosen ->
        val n = df.rowCount
        val best = DoubleArray(n)
        val seen = BooleanArray(n)
        // as DoubleArray.min() and max() of the numbers of the row in the order of the columns
        for (column in chosen) df.forEachRowNumber(column) { i, v ->
            best[i] = if (!seen[i]) v else if (largest) maxOf(best[i], v) else minOf(best[i], v)
            seen[i] = true
        }
        DoubleColumn(best, NullMask.of(n) { !seen[it] })
    }

private fun <R, C> DataFrame<R, C, *>.rowStatistic(
    into: C,
    columns: Array<out C>,
    compute: (DataFrame<R, C, *>, List<C>) -> DataColumn<*>,
): DataFrame<R, C, Any?> {
    for (column in columns) require(columnIndex.contains(column)) { "No column $column" }
    val named = columns.toList()
    return withComputedColumn(into, Double::class) { df ->
        compute(df, named.ifEmpty { df.columns().filter { df.getColumnClass(it) in ColumnSlice.NUMERIC } })
    }
}

/** Calls [action] with the index and number of every row of the [column] that holds one (nulls and other values left out, NaN a number). */
private inline fun <C> DataFrame<*, C, *>.forEachRowNumber(column: C, crossinline action: (index: Int, value: Double) -> Unit) {
    // a column of numbers held unboxed in chunks of rows (in parallel where overBlocks is: each row its own element of
    // the arrays the actions write, its columns added in their order): short loops, compiled whole, rather than one
    // over every row, compiled on the stack while it runs
    val slice = columnSlice(column)
    val c = slice?.column
    if (c is DoubleColumn || c is IntColumn || c is LongColumn) {
        val n = slice.size
        overBlocks(n, doubleChunks(n)) { _, from, to -> slice.forEachDoubleInBlocks(from, to) { i, v -> action(i, v) } }
        return
    }
    if (slice?.forEachDouble { i, v -> action(i, v) } == true) return
    val values = readValues(column)
    for (i in values.indices) (values[i] as? Number)?.let { action(i, it.toDouble()) }
}

private inline fun <R, C> DataRow<R, C>.forEachNumber(columns: Array<out C>, action: (Double) -> Unit) {
    if (columns.isNotEmpty()) for (column in columns) withNumber(column, action)
    else {
        @Suppress("UNCHECKED_CAST")
        val numeric = numericColumns(dataFrame) as Array<C>
        for (column in numeric) withNumber(column, action)
    }
}

/**
 * The numeric columns of a data frame, for the statistics of its rows that name none, and the data frame and index of
 * columns they were found for. The last one asked is kept: a column computed from them asks for the same data frame
 * row after row. Immutable, so that threads reading it at once see it whole, or another and find their own.
 */
private class NumericColumns(val dataFrame: DataFrame<*, *, *>, val index: UniqueIndex<*>, val count: Int, val columns: Array<Any?>)

private var lastNumericColumns: NumericColumns? = null

private fun <C> numericColumns(dataFrame: DataFrame<*, C, *>): Array<Any?> {
    val index = dataFrame.columnIndex
    val count = dataFrame.columnCount
    lastNumericColumns?.let { if (it.dataFrame === dataFrame && it.index === index && it.count == count) return it.columns }
    val columns = dataFrame.columns().filter { dataFrame.getColumnClass(it) in ColumnSlice.NUMERIC }.toTypedArray<Any?>()
    lastNumericColumns = NumericColumns(dataFrame, index, count, columns)
    return columns
}

/** Calls [action] with the number of the [column] if it holds one: unboxed from a column store, NaN told from null. */
private inline fun <R, C> DataRow<R, C>.withNumber(column: C, action: (Double) -> Unit) {
    val value = double(column)
    if (!value.isNaN()) action(value) else (this[column] as? Number)?.let { action(it.toDouble()) }
}

private fun <R, C> DataRow<R, C>.numbers(columns: Array<out C>): DoubleArray {
    val values = DoubleArrayList()
    forEachNumber(columns) { values.add(it) }
    return values.toDoubleArray()
}
