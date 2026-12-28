/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.reflect.KClass

/*
 * The cumulative family (cumMax, cumMin, cumProd, cumCount), pctChange and the methods of rank, after Polars: of a
 * data frame, within the groups of a GroupBy, or over groups (see Over). Each adds (or replaces) a column, a view
 * computed when first read and again after any change of the data frame, on primitive arrays.
 */

/**
 * How [rank] numbers equal values: as Polars' and pandas' `rank` methods.
 *
 * @author Luc Girardin
 */
enum class RankMethod {
    /** The mean of the ranks they share (a Double). */
    AVERAGE,

    /** The lowest of the ranks they share (as in sports). */
    MIN,

    /** The highest of the ranks they share. */
    MAX,

    /** The rank of the value among the distinct values: no gap after equal ones. */
    DENSE,

    /** A rank each, in the order of the rows. */
    ORDINAL,
}

private val INTEGRAL: Set<KClass<*>> = setOf(Int::class, Long::class, Short::class, Byte::class)

/**
 * A column [into] (the [column] itself by default) added or replaced with the largest number of the [column] so far,
 * in the order of the rows (from the last if [reverse]), as Polars' `cum_max`: nulls left null and NaN left out (the
 * largest so far there, NaN before any number). A column of Int or Long stays one, others are Doubles.
 */
fun <R, C> DataFrame<R, C, *>.cumMax(column: C, into: C = column, reverse: Boolean = false): DataFrame<R, C, Any?> =
    cumulative(this, emptyList(), column, into, Cumulative.MAX, reverse)

/** The smallest number of the [column] so far (as [cumMax]), as Polars' `cum_min`. */
fun <R, C> DataFrame<R, C, *>.cumMin(column: C, into: C = column, reverse: Boolean = false): DataFrame<R, C, Any?> =
    cumulative(this, emptyList(), column, into, Cumulative.MIN, reverse)

/**
 * The product of the numbers of the [column] so far, as Polars' `cum_prod`: nulls left null and not multiplied, NaN
 * making the products after it NaN. Longs for a column of integers, else Doubles.
 */
fun <R, C> DataFrame<R, C, *>.cumProd(column: C, into: C = column, reverse: Boolean = false): DataFrame<R, C, Any?> =
    cumulative(this, emptyList(), column, into, Cumulative.PROD, reverse)

/** The number of values (not null) of the [column] so far, as Polars' `cum_count`: an Int in every row. */
fun <R, C> DataFrame<R, C, *>.cumCount(column: C, into: C = column, reverse: Boolean = false): DataFrame<R, C, Any?> =
    cumulative(this, emptyList(), column, into, Cumulative.COUNT, reverse)

/**
 * A column [into] (the [column] itself by default) added or replaced with the change of the number of the [column]
 * from the one [periods] rows earlier (later if negative), as a fraction: x / x[-periods] - 1, as Polars' `pct_change`
 * (a Double, null where either is null or outside the data frame; no value filled in).
 */
fun <R, C> DataFrame<R, C, *>.pctChange(column: C, periods: Int = 1, into: C = column): DataFrame<R, C, Any?> =
    percentChanges(this, emptyList(), column, periods, into)

/**
 * A column [into] added (or replaced) with the rank of the value of the [column] in each row, from 1, equal values
 * ranked as [method] says, from the largest if [descending]; nulls null, NaN the largest number; values compared as by
 * [sortBy]. As Polars' `rank`: Doubles for [RankMethod.AVERAGE], else Ints.
 */
fun <R, C> DataFrame<R, C, *>.rank(column: C, into: C, method: RankMethod, descending: Boolean = false): DataFrame<R, C, Any?> =
    ranks(this, emptyList(), column, into, method, descending)

/** [DataFrame.cumMax] within each group, the rows of a group in their order. */
fun <C> GroupBy<C>.cumMax(column: C, into: C = column, reverse: Boolean = false): DataFrame<*, C, Any?> =
    cumulative(dataFrame, keys, column, into, Cumulative.MAX, reverse)

/** [DataFrame.cumMin] within each group. */
fun <C> GroupBy<C>.cumMin(column: C, into: C = column, reverse: Boolean = false): DataFrame<*, C, Any?> =
    cumulative(dataFrame, keys, column, into, Cumulative.MIN, reverse)

/** [DataFrame.cumProd] within each group. */
fun <C> GroupBy<C>.cumProd(column: C, into: C = column, reverse: Boolean = false): DataFrame<*, C, Any?> =
    cumulative(dataFrame, keys, column, into, Cumulative.PROD, reverse)

/** [DataFrame.cumCount] within each group. */
fun <C> GroupBy<C>.cumCount(column: C, into: C = column, reverse: Boolean = false): DataFrame<*, C, Any?> =
    cumulative(dataFrame, keys, column, into, Cumulative.COUNT, reverse)

/** [DataFrame.pctChange] within each group (null where the earlier row is outside the group). */
fun <C> GroupBy<C>.pctChange(column: C, periods: Int = 1, into: C = column): DataFrame<*, C, Any?> =
    percentChanges(dataFrame, keys, column, periods, into)

/** [DataFrame.rank] within each group: the rank of the value among those of its group. */
fun <C> GroupBy<C>.rank(column: C, into: C = column, method: RankMethod = RankMethod.AVERAGE, descending: Boolean = false): DataFrame<*, C, Any?> =
    ranks(dataFrame, keys, column, into, method, descending)

/**
 * What is accumulated from row to row.
 *
 * @author Luc Girardin
 */
internal enum class Cumulative { SUM, MAX, MIN, PROD, COUNT }

/** The cumulative [op] of the [column] within the groups of the [keys] (all the rows if none) into [into]. */
internal fun <R, C> cumulative(df: DataFrame<R, C, *>, keys: List<C>, column: C, into: C, op: Cumulative, reverse: Boolean): DataFrame<R, C, Any?> {
    require(df.columnIndex.contains(column)) { "No column $column" }
    for (key in keys) require(df.columnIndex.contains(key)) { "No column $key" }
    val columnClass = df.getColumnClass(column)
    val integral = columnClass in INTEGRAL
    val type: KClass<*> = when (op) {
        Cumulative.COUNT -> Int::class
        Cumulative.SUM -> Double::class
        Cumulative.PROD -> if (integral) Long::class else Double::class
        Cumulative.MAX, Cumulative.MIN -> if (columnClass == Int::class) Int::class else if (integral) Long::class else Double::class
    }
    return df.withComputedColumn(into, type) { d ->
        val n = d.rowCount
        // without keys one run of all the rows, as they are (null)
        val runs = if (keys.isEmpty()) null else runs(d.groups(keys))
        val offsets = runs?.offsets ?: intArrayOf(0, n)
        // the rows of the run g in the order to go through
        fun forEachRun(action: (rows: IntArray?, from: Int, to: Int, step: Int) -> Unit) {
            for (g in 0 until offsets.size - 1) {
                val from = offsets[g]
                val to = offsets[g + 1]
                if (reverse) action(runs?.rows, to - 1, from - 1, -1) else action(runs?.rows, from, to, 1)
            }
        }
        val integers = if (integral && op != Cumulative.COUNT && op != Cumulative.SUM) d.readIntegers(column) ?: d.readValues(column).let { all ->
            val nulls = BooleanArray(n) { all[it] !is Number }
            LongArray(n) { (all[it] as? Number)?.toLong() ?: 0L } to (if (nulls.any { it }) nulls else null)
        } else null
        when {
            op == Cumulative.COUNT -> {
                val slice = d.columnSlice(column)
                val values = if (slice == null) d.readValues(column) else null
                val counts = IntArray(n)
                forEachRun { rows, from, to, step ->
                    var count = 0
                    var p = from
                    while (p != to) {
                        val i = if (rows == null) p else rows[p]
                        if (if (slice != null) !slice.isNull(i) else values!![i] != null) count++
                        counts[i] = count
                        p += step
                    }
                }
                IntColumn(counts)
            }
            integers != null -> {
                val (longs, nulls) = integers
                val result = LongArray(n)
                forEachRun { rows, from, to, step ->
                    var seen = false
                    var acc = if (op == Cumulative.PROD) 1L else 0L
                    var p = from
                    while (p != to) {
                        val i = if (rows == null) p else rows[p]
                        if (nulls == null || !nulls[i]) {
                            val v = longs[i]
                            acc = when (op) {
                                Cumulative.MAX -> if (!seen || v > acc) v else acc
                                Cumulative.MIN -> if (!seen || v < acc) v else acc
                                else -> acc * v
                            }
                            seen = true
                            result[i] = acc
                        }
                        p += step
                    }
                }
                val mask = nulls?.let { flags -> flagMask(flags) }
                if (type == Int::class) IntColumn(IntArray(n) { result[it].toInt() }, mask) else LongColumn(result, mask)
            }
            else -> {
                val (values, nulls) = d.doublesOf(column, share = true)
                val result = DoubleArray(n)
                forEachRun { rows, from, to, step ->
                    var seen = false
                    var acc = if (op == Cumulative.PROD) 1.0 else 0.0
                    var p = from
                    while (p != to) {
                        val i = if (rows == null) p else rows[p]
                        if (nulls == null || !nulls[i]) {
                            val v = values[i]
                            when (op) {
                                Cumulative.MAX -> if (!v.isNaN() && (!seen || v > acc)) { acc = v; seen = true }
                                Cumulative.MIN -> if (!v.isNaN() && (!seen || v < acc)) { acc = v; seen = true }
                                Cumulative.PROD -> { acc *= v; seen = true }
                                else -> { acc += v; seen = true }
                            }
                            result[i] = if (seen) acc else Double.NaN
                        }
                        p += step
                    }
                }
                DoubleColumn(result, nulls?.let { flags -> flagMask(flags) })
            }
        }
    }
}

internal fun <R, C> percentChanges(df: DataFrame<R, C, *>, keys: List<C>, column: C, periods: Int, into: C): DataFrame<R, C, Any?> {
    require(df.columnIndex.contains(column)) { "No column $column" }
    return df.withComputedColumn(into, Double::class) { d ->
        val (values, nulls) = d.doublesOf(column)
        val n = values.size
        val earlier = shiftedAddresses(runs(d.groups(keys)), n, periods)
        val missing = BooleanArray(n)
        val result = DoubleArray(n) { i ->
            val e = earlier[i]
            if (e < 0 || (nulls != null && (nulls[i] || nulls[e]))) { missing[i] = true; 0.0 } else values[i] / values[e] - 1
        }
        DoubleColumn(result, flagMask(missing))
    }
}

internal fun <R, C> ranks(df: DataFrame<R, C, *>, keys: List<C>, column: C, into: C, method: RankMethod, descending: Boolean): DataFrame<R, C, Any?> {
    require(df.columnIndex.contains(column)) { "No column $column" }
    for (key in keys) require(df.columnIndex.contains(key)) { "No column $key" }
    return df.withComputedColumn(into, if (method == RankMethod.AVERAGE) Double::class else Int::class) { d ->
        val n = d.rowCount
        val sorted = d.sortedAddresses(listOf(column), listOf(descending), listOf(false))
        val key = d.sortColumn(column)
        val nulls = key.nulls
        // the rows sorted by group (stably: by value within each), the groups one after the other
        val order: IntArray
        val bounds: IntArray
        if (keys.isEmpty()) {
            order = sorted
            bounds = intArrayOf(0, n)
        } else {
            val groups = d.groups(keys)
            bounds = IntArray(groups.count + 1)
            for (g in groups.codes) bounds[g + 1]++
            for (g in 1..groups.count) bounds[g] += bounds[g - 1]
            val fill = bounds.copyOf()
            order = IntArray(n)
            for (a in sorted) order[fill[groups.codes[a]]++] = a
        }
        val ranks = DoubleArray(n)
        for (g in 0 until bounds.size - 1) {
            val start = bounds[g]
            val end = bounds[g + 1]
            var i = start
            var dense = 0
            // the nulls come last in each group
            while (i < end && (nulls == null || !nulls[order[i]])) {
                var j = i
                while (j + 1 < end && (nulls == null || !nulls[order[j + 1]]) && key.compareValues(order[j + 1], order[i]) == 0) j++
                dense++
                for (t in i..j) {
                    ranks[order[t]] = when (method) {
                        RankMethod.AVERAGE -> (i + j - 2 * start) / 2.0 + 1
                        RankMethod.MIN -> (i - start + 1).toDouble()
                        RankMethod.MAX -> (j - start + 1).toDouble()
                        RankMethod.DENSE -> dense.toDouble()
                        RankMethod.ORDINAL -> (t - start + 1).toDouble()
                    }
                }
                i = j + 1
            }
        }
        val mask = nulls?.let { flags -> flagMask(flags) }
        if (method == RankMethod.AVERAGE) DoubleColumn(ranks, mask) else IntColumn(IntArray(n) { ranks[it].toInt() }, mask)
    }
}
