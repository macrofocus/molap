/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.sql

import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.ComputedFrame
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.GroupAggregation
import org.molap.dataframe.Groups
import org.molap.dataframe.LongColumn
import org.molap.dataframe.NullMask
import org.molap.dataframe.aggregate
import org.molap.dataframe.columnAt
import org.molap.dataframe.columnSlice
import org.molap.dataframe.forEachDouble
import org.molap.dataframe.groups
import org.molap.dataframe.readValues
import org.molap.index.IntegerRangeUniqueIndex
import kotlin.math.sqrt

/**
 * The rows of [source] grouped by the values of the [keys] (one group of all the rows, even none, if no key), the
 * aggregations [specs] of each group: a view, a row per group in the order the groups first appear, the columns the
 * keys then the aggregations, computed when first read and again after a change of [source].
 *
 * With the semantics of SQL: aggregations ignore nulls; SUM, AVG, MIN, MAX, MEDIAN and the quantiles of a group without
 * a value are null, so are the variances and standard deviations of samples of fewer than two values; COUNT(x) counts
 * the values that are not null, COUNT(DISTINCT x) the distinct ones.
 */
internal fun aggregateFrame(source: AnyFrame, keys: List<String>, specs: List<AggSpec>): AnyFrame =
    ComputedFrame<String>(listOf(source)) {
        val n = source.rowCount
        val groups = if (keys.isEmpty()) Groups(1, IntArray(n), intArrayOf(if (n > 0) 0 else -1)) else source.withEqualNumbers(keys).groups(keys)
        val k = groups.count
        val columns = ArrayList<Pair<String, DataColumn<*>>>()
        for (key in keys) columns.add(key to source.columnAt(key, groups.firsts))
        for (spec in specs) columns.add(spec.into to aggregation(source, keys, groups, spec))
        ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, k - 1), columns)
    }.anyFrame()

private val INTEGERS = setOf(Int::class, Long::class, Short::class, Byte::class)

private fun aggregation(source: AnyFrame, keys: List<String>, groups: Groups, spec: AggSpec): DataColumn<*> {
    val k = groups.count
    val codes = groups.codes
    val n = codes.size
    val column = spec.column
    return when (spec.kind) {
        AggKind.COUNT_STAR -> {
            val counts = LongArray(k)
            for (g in codes) counts[g]++
            LongColumn(counts)
        }
        AggKind.COUNT -> LongColumn(counts(source, column!!, groups))
        AggKind.COUNT_DISTINCT -> {
            // the distinct pairs of a group and a value, those of a value counted in their group
            val pairs = (keys + column!!).let { source.withEqualNumbers(it).groups(it) }
            val nulls = nulls(source, column)
            val counts = LongArray(k)
            for (p in 0 until pairs.count) {
                val r = pairs.firsts[p]
                if (nulls == null || !nulls[r]) counts[codes[r]]++
            }
            LongColumn(counts)
        }
        AggKind.SUM -> {
            if (source.getColumnClass(column!!) in INTEGERS) {
                val counts = counts(source, column, groups)
                val sums = aggregate(source, groups, GroupAggregation(column, column, GroupAggregation.Kind.SUM)) as LongColumn
                LongColumn(sums.values, NullMask.of(k) { counts[it] == 0L })
            } else {
                val sums = DoubleArray(k)
                val counts = IntArray(k)
                forEachNumber(source, column) { i, v -> val g = codes[i]; sums[g] += v; counts[g]++ }
                DoubleColumn(sums, NullMask.of(k) { counts[it] == 0 })
            }
        }
        AggKind.AVG -> {
            val sums = DoubleArray(k)
            val counts = IntArray(k)
            forEachNumber(source, column!!) { i, v -> val g = codes[i]; sums[g] += v; counts[g]++ }
            DoubleColumn(DoubleArray(k) { if (counts[it] == 0) 0.0 else sums[it] / counts[it] }, NullMask.of(k) { counts[it] == 0 })
        }
        AggKind.MIN -> aggregate(source, groups, GroupAggregation(column!!, column, GroupAggregation.Kind.MIN))
        AggKind.MAX -> aggregate(source, groups, GroupAggregation(column!!, column, GroupAggregation.Kind.MAX))
        AggKind.MEDIAN -> aggregate(source, groups, GroupAggregation(column!!, column, GroupAggregation.Kind.MEDIAN))
        AggKind.QUANTILE -> aggregate(source, groups, GroupAggregation(column!!, column, GroupAggregation.Kind.PERCENTILE, percentile = spec.parameter * 100))
        AggKind.STDDEV_SAMP, AggKind.STDDEV_POP, AggKind.VAR_SAMP, AggKind.VAR_POP -> {
            val sums = DoubleArray(k)
            val counts = IntArray(k)
            forEachNumber(source, column!!) { i, v -> val g = codes[i]; sums[g] += v; counts[g]++ }
            val squares = DoubleArray(k)
            forEachNumber(source, column) { i, v ->
                val g = codes[i]
                val d = v - sums[g] / counts[g]
                squares[g] += d * d
            }
            val sample = spec.kind == AggKind.STDDEV_SAMP || spec.kind == AggKind.VAR_SAMP
            val root = spec.kind == AggKind.STDDEV_SAMP || spec.kind == AggKind.STDDEV_POP
            val minimum = if (sample) 2 else 1
            DoubleColumn(
                DoubleArray(k) { g ->
                    if (counts[g] < minimum) 0.0 else (squares[g] / (counts[g] - if (sample) 1 else 0)).let { if (root) sqrt(it) else it }
                },
                NullMask.of(k) { counts[it] < minimum },
            )
        }
        AggKind.FIRST, AggKind.LAST -> {
            val rows = IntArray(k) { -1 }
            if (spec.kind == AggKind.FIRST) {
                for (i in n - 1 downTo 0) rows[codes[i]] = i
            } else {
                for (i in 0 until n) rows[codes[i]] = i
            }
            source.columnAt(column!!, rows)
        }
    }
}

/** Calls [action] with the index and value of every row of the [column] that holds a number. */
private inline fun forEachNumber(source: AnyFrame, column: String, action: (index: Int, value: Double) -> Unit) {
    if (source.columnSlice(column)?.forEachDouble(action) == true) return
    val values = source.readValues(column)
    for (i in values.indices) {
        val v = values[i]
        if (v is Number) action(i, v.toDouble())
    }
}

/** The number of values of the [column] that are not null in each of the [groups]. */
private fun counts(source: AnyFrame, column: String, groups: Groups): LongArray {
    val counts = LongArray(groups.count)
    val nulls = nulls(source, column)
    val codes = groups.codes
    if (nulls == null) for (g in codes) counts[g]++
    else for (i in codes.indices) if (!nulls[i]) counts[codes[i]]++
    return counts
}

/** Where the values of the [column] are null, by row (null if none is). */
private fun nulls(source: AnyFrame, column: String): BooleanArray? {
    val n = source.rowCount
    val slice = source.columnSlice(column)
    if (slice != null) {
        if (!slice.column.hasNulls && slice.addresses?.any { it < 0 } != true) return null
        return BooleanArray(n) { slice.isNull(it) }
    }
    val values = source.readValues(column)
    return if (values.any { it == null }) BooleanArray(n) { values[it] == null } else null
}
