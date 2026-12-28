/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.network

import org.molap.collection.UniversalComparator
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DataColumnBuilder
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.GroupAggregation
import org.molap.dataframe.GroupAggregation.Kind
import org.molap.dataframe.Groups
import org.molap.dataframe.IntColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.aggregated
import org.molap.dataframe.customOf
import org.molap.dataframe.doublesOf
import org.molap.dataframe.filterRows
import org.molap.graph.Descent
import org.molap.graph.dataColumnAt
import org.molap.graph.requireWeight

/** The most pairs of a node and one above it that a roll-up makes, unless told otherwise. */
internal const val MAXIMUM_PAIRS = 50_000_000

/** Those that the value of one row decides, however often it is seen: added up from the bottom, with several parents too. */
private val OF_ONE_ROW = setOf(Kind.MIN, Kind.MAX, Kind.FIRST, Kind.LAST)

/** Those added up from the bottom where each node has one right above it at most, so that each row comes once. */
private val ADDED_UP = OF_ONE_ROW + setOf(Kind.SUM, Kind.COUNT, Kind.MEAN)

/**
 * The [aggregations] of the rows of [nodes] below each and, unless [strict], of the row itself: a column for each. The
 * others than those that can be added up from the bottom are of the rows repeated for each one above them, [limit] at most.
 */
internal fun <C> rolledUp(nodes: DataFrame<*, C, *>, descent: Descent, strict: Boolean, limit: Int, aggregations: List<GroupAggregation<C>>): List<DataColumn<*>> {
    val quick = if (descent.parents != null) ADDED_UP else OF_ONE_ROW
    // the same number, found several times as fast
    val others = aggregations.filter { it.kind !in quick }.map { if (it.kind == Kind.COUNT_DISTINCT) GroupAggregation(it.into, it.column, Kind.N_UNIQUE) else it }
    val repeated = if (others.isEmpty()) emptyList() else ofPairs(nodes, descent.pairs(strict, limit), others)
    var next = 0
    return aggregations.map { if (it.kind in quick) fromBelow(nodes, descent, strict, it) else repeated[next++] }
}

private fun <C> fromBelow(nodes: DataFrame<*, C, *>, descent: Descent, strict: Boolean, a: GroupAggregation<C>): DataColumn<*> {
    val n = descent.order.size
    return when (a.kind) {
        Kind.COUNT -> IntColumn(sumsOfInts(descent, strict))
        Kind.SUM -> when (val own = aggregated(nodes, Groups(n), listOf(a)).single()) {
            // a group for each row: its number, of the class that the sums of groupBy have
            is LongColumn -> LongColumn(sumsOf(descent, strict, own.values))
            else -> DoubleColumn(sumsOf(descent, strict, (own as DoubleColumn).values))
        }
        Kind.MEAN -> {
            val (values, nulls) = nodes.doublesOf(a.column!!)
            val sums = sumsOf(descent, strict, if (nulls == null) values else DoubleArray(n) { if (nulls[it]) 0.0 else values[it] })
            val counts = if (nulls == null) sumsOfInts(descent, strict) else sumsOf(descent, strict, LongArray(n) { if (nulls[it]) 0 else 1 }).let { all -> IntArray(n) { all[it].toInt() } }
            DoubleColumn(DoubleArray(n) { if (counts[it] == 0) Double.NaN else sums[it] / counts[it] })
        }
        else -> {
            val values = nodes.dataColumnAt(a.column!!)
            values.slice(when (a.kind) {
                Kind.FIRST -> bestOf(descent, strict, { true }) { x, y -> x < y }
                Kind.LAST -> bestOf(descent, strict, { true }) { x, y -> x > y }
                else -> extremes(descent, strict, values, a.kind == Kind.MAX)
            })
        }
    }
}

/**
 * The row with the smallest or [largest] of the [values] below each node, the first of equal ones: nulls and NaN ignored, but a
 * column of doubles gives NaN where there is no number, both as groupBy.
 */
private fun extremes(descent: Descent, strict: Boolean, values: DataColumn<*>, largest: Boolean): IntArray {
    val hasValue = { row: Int -> !values.isNull(row) }
    return when (values) {
        is DoubleColumn -> {
            val v = values.values
            bestOf(descent, strict, hasValue) { x, y -> !v[x].isNaN() && (v[y].isNaN() || (if (largest) v[x] > v[y] else v[x] < v[y]) || (v[x] == v[y] && x < y)) }
        }
        is IntColumn -> bestOf(descent, strict, hasValue) { x, y -> if (largest) values.values[x] > values.values[y] else values.values[x] < values.values[y] }
        is LongColumn -> bestOf(descent, strict, hasValue) { x, y -> if (largest) values.values[x] > values.values[y] else values.values[x] < values.values[y] }
        else -> {
            val comparator = UniversalComparator()
            val counts = BooleanArray(values.size) { row -> values[row].let { it != null && !(it is Number && it.toDouble().isNaN()) } }
            bestOf(descent, strict, { counts[it] }) { x, y -> comparator.compare(values[x], values[y]).let { if (it == 0) x < y else (it > 0) == largest } }
        }
    }
}

/** The best row below each node by its number, of those that [counts], -1 if there is none. */
private inline fun bestOf(descent: Descent, strict: Boolean, counts: (row: Int) -> Boolean, isBetter: (row: Int, than: Int) -> Boolean): IntArray {
    val best = IntArray(descent.order.size) { -1 }
    val result = if (strict) IntArray(best.size) else best
    for (i in best.indices.reversed()) {
        val node = descent.order[i]
        // all those below have been here already
        if (strict) result[node] = best[node]
        if (counts(node) && (best[node] < 0 || isBetter(node, best[node]))) best[node] = node
        val row = best[node]
        if (row < 0) continue
        val parents = descent.parents
        if (parents != null) {
            val above = parents[node]
            if (above >= 0 && (best[above] < 0 || isBetter(row, best[above]))) best[above] = row
        } else {
            descent.forEachAbove(node) { _, above -> if (best[above] < 0 || isBetter(row, best[above])) best[above] = row }
        }
    }
    return result
}

/** The number of nodes below each, and itself unless [strict]. */
internal fun sumsOfInts(descent: Descent, strict: Boolean): IntArray {
    val parents = descent.parents!!
    val below = IntArray(descent.order.size)
    for (i in below.indices.reversed()) {
        val node = descent.order[i]
        if (parents[node] >= 0) below[parents[node]] += below[node] + 1
    }
    return if (strict) below else IntArray(below.size) { below[it] + 1 }
}

private fun sumsOf(descent: Descent, strict: Boolean, own: LongArray): LongArray {
    val parents = descent.parents!!
    val below = LongArray(own.size)
    for (i in own.indices.reversed()) {
        val node = descent.order[i]
        if (parents[node] >= 0) below[parents[node]] += below[node] + own[node]
    }
    return if (strict) below else LongArray(own.size) { below[it] + own[it] }
}

private fun sumsOf(descent: Descent, strict: Boolean, own: DoubleArray): DoubleArray {
    val parents = descent.parents!!
    val below = DoubleArray(own.size)
    for (i in own.indices.reversed()) {
        val node = descent.order[i]
        if (parents[node] >= 0) below[parents[node]] += below[node] + own[node]
    }
    return if (strict) below else DoubleArray(own.size) { below[it] + own[it] }
}

/** The [aggregations] of the rows of the groups of [pairs], a value for each node: that of no rows where it has no group. */
private fun <C> ofPairs(nodes: DataFrame<*, C, *>, pairs: Descent.Pairs, aggregations: List<GroupAggregation<C>>): List<DataColumn<*>> {
    val (custom, kernels) = aggregations.partition { it.kind == Kind.CUSTOM }
    val repeated = if (kernels.isEmpty()) emptyList() else aggregated(rowsOf(nodes, pairs.rows, kernels), pairs.groups, kernels)
    // a function of the caller is given the rows of the nodes themselves, not all the columns repeated
    val fixed = if (custom.isEmpty()) null else rowsOf(nodes, null, custom)
    val groups = if (custom.isEmpty()) null else rowsByGroup(pairs)
    var next = 0
    return aggregations.map { a ->
        val column = if (fixed != null && a.kind == Kind.CUSTOM) customOf(fixed, a, pairs.groups.count, groups!!) else repeated[next++]
        if (pairs.groupOf.none { it < 0 }) return@map column.slice(pairs.groupOf)
        val none = ofNoRows(fixed, a, column)
        if (none == null) column.slice(pairs.groupOf)
        else DataColumnBuilder(column.type, pairs.groupOf.size, lenient = true).apply { for (g in pairs.groupOf) add(if (g < 0) none else column[g]) }.build()
    }
}

/** The rows of each group of the [pairs], in their order. */
private fun rowsByGroup(pairs: Descent.Pairs): (group: Int) -> IntArray {
    val codes = pairs.groups.codes
    val starts = IntArray(pairs.groups.count + 1)
    for (g in codes) starts[g + 1]++
    for (g in 1 until starts.size) starts[g] += starts[g - 1]
    val next = starts.copyOf()
    val sorted = IntArray(codes.size)
    for (i in codes.indices) sorted[next[codes[i]]++] = pairs.rows[i]
    return { g -> sorted.copyOfRange(starts[g], starts[g + 1]) }
}

/** What the aggregation [a] gives of no rows, in the class of its [column]: a function of the caller, of none of the rows [fixed]. */
private fun <C> ofNoRows(fixed: DataFrame<*, C, *>?, a: GroupAggregation<C>, column: DataColumn<*>): Any? = when (a.kind) {
    Kind.SUM -> if (column is LongColumn) 0L else 0.0
    Kind.PRODUCT -> if (column is LongColumn) 1L else 1.0
    Kind.COUNT, Kind.COUNT_DISTINCT, Kind.N_UNIQUE -> 0
    Kind.MEAN, Kind.STD, Kind.VARIANCE, Kind.CORR -> Double.NaN
    Kind.CUSTOM -> a.custom!!(fixed!!.filterRows { IntArray(0) })
    else -> null
}

/**
 * The total of the numbers of the [column] below each node, each multiplied by the [quantities] of the links on every way
 * down to it, and, unless [strict], its own: null as 0.
 */
internal fun <C> sumOfQuantities(nodes: DataFrame<*, C, *>, descent: Descent, strict: Boolean, column: C, quantities: DoubleArray): DoubleArray {
    val (values, nulls) = nodes.doublesOf(column)
    val below = DoubleArray(values.size)
    val all = DoubleArray(values.size)
    for (i in all.indices.reversed()) {
        val node = descent.order[i]
        all[node] = below[node] + if (nulls != null && nulls[node]) 0.0 else values[node]
        descent.forEachAbove(node) { link, above -> below[above] += requireWeight(quantities[link], link, "quantity") * all[node] }
    }
    return if (strict) below else all
}

/** How much of each node there is in one of the node [top]: the [quantities] of the links multiplied along each way down to it, added up; -1 if there is no way. */
internal fun quantitiesIn(top: Int, descent: Descent, quantities: DoubleArray): DoubleArray {
    val amounts = DoubleArray(descent.order.size) { -1.0 }
    amounts[top] = 1.0
    for (node in descent.order) {
        if (amounts[node] < 0) continue
        descent.forEachBelow(node) { link, below ->
            val amount = amounts[node] * requireWeight(quantities[link], link, "quantity")
            amounts[below] = if (amounts[below] < 0) amount else amounts[below] + amount
        }
    }
    return amounts
}
