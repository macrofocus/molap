/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/*
 * Window aggregates, after Polars' `over`: df.over("category").mean("value", into = "mean_cat") gives every row the
 * mean of its group, the rows kept as they are. The groups coded once (the group kernel of groupBy), each aggregation
 * computed per group as GroupBy computes it, then gathered back to the rows by their group code.
 */

/**
 * The rows of the data frame in the groups of the values of the [keys] (all in one group if none), for aggregations
 * and window functions whose result is a column of the data frame, a value per row: as Polars' `expr.over(keys)`.
 */
fun <R, C> DataFrame<R, C, *>.over(vararg keys: C): Over<R, C> = Over(this, keys.asList())

/**
 * The aggregations and window functions over the groups of [DataFrame.over]: each adds (or replaces, in its place) a
 * column, a view computed when first read and again after any change of the data frame.
 *
 * @author Luc Girardin
 */
class Over<R, C> internal constructor(val dataFrame: DataFrame<R, C, *>, val keys: List<C>) {
    init {
        for (key in keys) require(dataFrame.columnIndex.contains(key)) { "No column $key" }
    }

    /**
     * The aggregations the [block] asks for (as [GroupBy.aggregate]), each a column of the value of its group in every
     * row: `df.over("city").aggregate { mean("price", into = "mean"); count("n") }`. A column whose key is that of a
     * column of the data frame replaces it in its place; the others are added at the end, in their order.
     */
    fun aggregate(block: GroupAggregations<C>.() -> Unit): DataFrame<R, C, Any?> {
        val aggregations = GroupAggregations<C>().apply(block).list.toList()
        for (a in aggregations) a.column?.let { require(dataFrame.columnIndex.contains(it)) { "No column $it" } }
        val names = aggregations.map { it.into }
        require(names.toSet().size == names.size) { "The same column twice: $names (pass into to name an aggregation)" }
        val keys = keys
        return AddedColumnsDataFrame(dataFrame, null, columnsFollowValues = false) { df ->
            val groups = df.groups(keys)
            aggregations.map { a -> a.into to org.molap.dataframe.aggregate(df, groups, a).slice(groups.codes) }
        }
    }

    /** The sum of the numbers of the [column] in the group of each row (Long for integers, else Double). */
    fun sum(column: C, into: C = column) = aggregate { sum(column, into) }

    /** The mean of the numbers of the [column] in the group of each row, NaN where none. */
    fun mean(column: C, into: C = column) = aggregate { mean(column, into) }

    /** The smallest value of the [column] in the group of each row. */
    fun min(column: C, into: C = column) = aggregate { min(column, into) }

    /** The largest value of the [column] in the group of each row. */
    fun max(column: C, into: C = column) = aggregate { max(column, into) }

    /** The median of the numbers of the [column] in the group of each row. */
    fun median(column: C, into: C = column) = aggregate { median(column, into) }

    /** The standard deviation of the numbers of the [column] (of a sample) in the group of each row. */
    fun std(column: C, into: C = column) = aggregate { std(column, into) }

    /** The variance of the numbers of the [column] (of a sample) in the group of each row. */
    fun variance(column: C, into: C = column) = aggregate { variance(column, into) }

    /** The [quantile] (from 0 to 1) of the numbers of the [column] in the group of each row, as [method] says. */
    fun quantile(column: C, quantile: Double, into: C = column, method: Interpolation = Interpolation.LINEAR) =
        aggregate { quantile(column, quantile, into, method) }

    /** The value of the [column] in the first row of the group of each row. */
    fun first(column: C, into: C = column) = aggregate { first(column, into) }

    /** The value of the [column] in the last row of the group of each row. */
    fun last(column: C, into: C = column) = aggregate { last(column, into) }

    /** The number of rows of the group of each row (an Int), as Polars' `pl.len().over(keys)`. */
    fun count(into: C) = aggregate { count(into) }

    /** The number of distinct values of the [column] (null one of them) in the group of each row. */
    fun nUnique(column: C, into: C = column) = aggregate { nUnique(column, into) }

    /** The product of the numbers of the [column] in the group of each row. */
    fun product(column: C, into: C = column) = aggregate { product(column, into) }

    /**
     * The rank of the value of the [column] among those of its group (see [DataFrame.rank]), as Polars'
     * `rank().over(keys)`: average ranks by default.
     */
    fun rank(column: C, into: C = column, method: RankMethod = RankMethod.AVERAGE, descending: Boolean = false): DataFrame<R, C, Any?> =
        ranks(dataFrame, keys, column, into, method, descending)

    /** The cumulative sum of the numbers of the [column] within the group of each row, in the order of the rows (a Double, nulls left null). */
    fun cumSum(column: C, into: C = column, reverse: Boolean = false): DataFrame<R, C, Any?> =
        cumulative(dataFrame, keys, column, into, Cumulative.SUM, reverse)

    /** [DataFrame.cumMax] within the group of each row. */
    fun cumMax(column: C, into: C = column, reverse: Boolean = false): DataFrame<R, C, Any?> =
        cumulative(dataFrame, keys, column, into, Cumulative.MAX, reverse)

    /** [DataFrame.cumMin] within the group of each row. */
    fun cumMin(column: C, into: C = column, reverse: Boolean = false): DataFrame<R, C, Any?> =
        cumulative(dataFrame, keys, column, into, Cumulative.MIN, reverse)

    /** [DataFrame.cumProd] within the group of each row. */
    fun cumProd(column: C, into: C = column, reverse: Boolean = false): DataFrame<R, C, Any?> =
        cumulative(dataFrame, keys, column, into, Cumulative.PROD, reverse)

    /** [DataFrame.cumCount] within the group of each row. */
    fun cumCount(column: C, into: C = column, reverse: Boolean = false): DataFrame<R, C, Any?> =
        cumulative(dataFrame, keys, column, into, Cumulative.COUNT, reverse)

    /** The value of the [column] [periods] rows earlier within the group of each row (see [DataFrame.shift]). */
    fun shift(column: C, periods: Int = 1, into: C = column): DataFrame<R, C, Any?> {
        require(dataFrame.columnIndex.contains(column)) { "No column $column" }
        return shifted(dataFrame, keys, column, periods, into)
    }

    /** The difference from the number [periods] rows earlier within the group of each row (see [DataFrame.diff]). */
    fun diff(column: C, periods: Int = 1, into: C = column): DataFrame<R, C, Any?> {
        require(dataFrame.columnIndex.contains(column)) { "No column $column" }
        return differences(dataFrame, keys, column, periods, into)
    }

    /** The change from the number [periods] rows earlier within the group of each row (see [DataFrame.pctChange]). */
    fun pctChange(column: C, periods: Int = 1, into: C = column): DataFrame<R, C, Any?> =
        percentChanges(dataFrame, keys, column, periods, into)

    /** The nulls of the [column] filled with the last value before them in their group (see [Update.forward]). */
    fun fillForward(column: C, limit: Int? = null, into: C = column): DataFrame<R, C, Any?> =
        filledAlong(dataFrame, keys, column, into, limit, backward = false)

    /** The nulls of the [column] filled with the next value after them in their group (see [Update.backward]). */
    fun fillBackward(column: C, limit: Int? = null, into: C = column): DataFrame<R, C, Any?> =
        filledAlong(dataFrame, keys, column, into, limit, backward = true)

    /** The nulls of the [column] interpolated within the group of each row (see [DataFrame.interpolate]). */
    fun interpolate(column: C, into: C = column, by: C? = null): DataFrame<R, C, Any?> =
        interpolated(dataFrame, keys, column, into, by)
}
