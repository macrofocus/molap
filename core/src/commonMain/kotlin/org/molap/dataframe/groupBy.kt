/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.collection.UniversalComparator
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/*
 * Grouping in the style of Kotlin DataFrame: df.groupBy("city").sum("price"),
 * df.groupBy("city", "year").aggregate { sum("price"); mean("price", into = "average"); count("n") }.
 *
 * The result is a view, as the other operations: computed when first read, and again after any change of the data
 * frame it is made of, which it tells its listeners. Its rows are the groups, in the order in which they first appear,
 * numbered from 0; its columns the columns grouped by (the values of the group) then the aggregations. For the cubes
 * of MOLAP, that keep the aggregations of every drill-down, see DataFrame.aggregate.
 */

/** The rows of the data frame grouped by the values of the [columns], to aggregate. */
fun <C> DataFrame<*, C, *>.groupBy(vararg columns: C): GroupBy<C> = GroupBy(this, columns.asList())

/**
 * The rows of a data frame grouped by the values of the [keys] (see [groupBy]), the groups in the order in which they
 * first appear, or as [sortByCount] or [sortByKey] say.
 *
 * @author Luc Girardin
 */
class GroupBy<C> internal constructor(
    val dataFrame: DataFrame<*, C, *>,
    val keys: List<C>,
    internal val order: GroupOrder = GroupOrder.APPEARANCE,
    /** The groups of the rows of [dataFrame] where they are known already (the rows sorted within their groups). */
    private val known: KnownGroups? = null,
    /** Where these groups are those of [sortedWithin] sorted within by [sortedBy], those unsorted, for [first] and [head]. */
    private val unsorted: GroupBy<C>? = null,
    private val sortedBy: RowOrder<C>? = null,
) {
    init {
        for (key in keys) require(dataFrame.columnIndex.contains(key)) { "No column $key" }
    }

    /** The groups and the aggregations the [block] asks for, in their order. */
    fun aggregate(block: GroupAggregations<C>.() -> Unit): DataFrame<Int, C, Any?> =
        GroupedDataFrame(dataFrame, keys, GroupAggregations<C>().apply(block).list.toList(), order)

    /** The values of the keys of the groups, a row per group. */
    fun keys(): DataFrame<Int, C, Any?> = aggregate {}

    /**
     * The groups ordered by their number of rows, largest first, or smallest first if not [descending] (equal ones in
     * the order they first appear).
     */
    fun sortByCount(descending: Boolean = true): GroupBy<C> =
        GroupBy(dataFrame, keys, if (descending) GroupOrder.COUNT else GroupOrder.COUNT_ASCENDING, known, unsorted, sortedBy)

    /**
     * The groups ordered by the values of their keys, or of some of them, the [columns] in their order (as [sortBy]:
     * the first one first, nulls last), or the reverse: `df.groupBy("country", "city").sortByKey("city")`.
     */
    fun sortByKey(vararg columns: C, descending: Boolean = false): GroupBy<C> {
        for (column in columns) require(column in keys) { "Not a key of the groups: $column (keys: $keys)" }
        return GroupBy(dataFrame, keys, GroupOrder(GroupOrder.By.KEYS, descending, columns.asList().ifEmpty { null }), known, unsorted, sortedBy)
    }

    /**
     * The rows of each group ordered by the values of the [columns] (as [DataFrame.sortBy]: stably, nulls last), the
     * groups in their order (after Kotlin DataFrame 1.0's sortBy of groups): what [first], [last], [concat], [groups],
     * [cumSum], [shift], [diff] and [rolling] see. `df.groupBy("city").sortByDescending("price").first()` is the
     * dearest of each city.
     */
    fun sortBy(vararg columns: C): GroupBy<C> = sortedWithin(RowOrder(columns.asList(), List(columns.size) { false }, List(columns.size) { false }))

    /** The rows of each group ordered by the values of the [columns], largest first, nulls last (see [sortBy]). */
    fun sortByDescending(vararg columns: C): GroupBy<C> = sortedWithin(RowOrder(columns.asList(), List(columns.size) { true }, List(columns.size) { false }))

    /** The rows of each group ordered as [order] says, column by column: `sortBy { "price".desc() and "name".asc() }`. */
    fun sortBy(order: SortColumns<C>.() -> RowOrder<C>): GroupBy<C> = sortedWithin(SortColumns<C>().order())

    private fun sortedWithin(order: RowOrder<C>): GroupBy<C> {
        for (column in order.columns) require(dataFrame.columnIndex.contains(column)) { "No column $column" }
        // the rows of each group together, the groups in their order: their groups known as the rows are sorted
        val known = KnownGroups()
        val sorted = dataFrame.filterRows { df ->
            // the group of each row, numbered in the order in which the groups first appear
            val grouped = rowsSortedWithin(df, groupsOf(df), order)
            known.record(grouped.rows, grouped.bounds)
            grouped.rows
        }
        return GroupBy(sorted, keys, this.order, known, this, order)
    }

    /** The rows of [df] by its [groups] as they first appear, those of each in the [order]. */
    private fun rowsSortedWithin(df: DataFrame<*, C, *>, groups: Groups, order: RowOrder<C>): GroupedRows {
        if (groups.rowCount > 0 && ParallelGroups.worth(groups.rowCount)) {
            parallelSortedWithin(df, groups, order.columns, order.descending, order.nullsFirst)?.let { return it }
        }
        val codes = groups.codes
        val byValues = df.sortedAddresses(order.columns, order.descending, order.nullsFirst)
        // the rows sorted stably by group: the groups as they first appear, the rows of each in the order of the values
        val starts = IntArray(groups.count + 1)
        for (g in codes) starts[g + 1]++
        for (g in 1 until starts.size) starts[g] += starts[g - 1]
        val bounds = starts.copyOf()
        val addresses = IntArray(codes.size)
        for (a in byValues) addresses[starts[codes[a]]++] = a
        return GroupedRows(bounds, addresses)
    }

    /** The first row of each of the [groups] of [df] in the [order], the groups as they first appear: not sorted if possible. */
    private fun firstRowsWithin(df: DataFrame<*, C, *>, groups: Groups, order: RowOrder<C>): IntArray =
        firstRowsSorted(df, groups, order.columns, order.descending, order.nullsFirst)
            ?: rowsSortedWithin(df, groups, order).let { sorted -> IntArray(groups.count) { sorted.rows[sorted.bounds[it]] } }

    /** Whether the rows are sorted within the groups already (for [last], [concat] or others): their first ones are at hand. */
    private val sortedAlready: Boolean get() = (dataFrame as? ReMappedDataFrame<*, *, *>)?.cacheRowIndex != null

    /** The groups of the rows of [df] (the [dataFrame] as it is now): known already, or coded. */
    private fun groupsOf(df: DataFrame<*, C, *>): Groups = known?.groupsOf(df) ?: df.groups(keys)

    /**
     * The rows of each group, as a data frame of their own (copied now, numbered from 0), in the order of the groups:
     * the data frames of the groups as they are now.
     */
    fun groups(): List<ColumnStoreDataFrame<Int, C>> {
        val groups = orderedGroups(dataFrame, keys, order, groupsOf(dataFrame))
        return groups.rows.map { addresses -> dataFrame.filterRows { addresses }.toColumnStore() }
    }

    /** Calls [action] with the values of the keys of each group (a row of [keys]) and its rows ([groups]). */
    fun forEach(action: (key: DataRow<Int, C>, group: ColumnStoreDataFrame<Int, C>) -> Unit) {
        val keys = keys()
        groups().forEachIndexed { g, group -> action(DataRow(keys, g), group) }
    }

    /** What [transform] makes of each group, in the order of the groups. */
    fun <T> map(transform: (key: DataRow<Int, C>, group: ColumnStoreDataFrame<Int, C>) -> T): List<T> {
        val keys = keys()
        return groups().mapIndexed { g, group -> transform(DataRow(keys, g), group) }
    }

    /** The groups for which [predicate] is true (on their rows), grouped again: a view that follows the data frame. */
    fun filter(predicate: (group: ColumnStoreDataFrame<Int, C>) -> Boolean): GroupBy<C> {
        val kept = dataFrame.filterRows { df ->
            val groups = orderedGroups(df, keys, GroupOrder.APPEARANCE, groupsOf(df))
            val keep = groups.rows.map { addresses -> predicate(df.filterRows { addresses }.toColumnStore()) }
            val result = IntArrayList(df.rowCount)
            for (i in 0 until df.rowCount) if (keep[groups.order[groups.codes[i]]]) result.add(i)
            result.toIntArray()
        }
        return GroupBy(kept, keys, order)
    }

    /** All the rows, those of each group together, the groups in their order, the rows of a group in theirs. */
    fun concat(): DataFrame<*, C, *> = dataFrame.filterRows { df ->
        orderedGroups(df, keys, order, groupsOf(df)).rows.let { rows -> IntArray(df.rowCount).also { all -> var i = 0; for (r in rows) for (a in r) all[i++] = a } }
    }

    /** The first row of each group, in the order of the groups (a view of the rows of the data frame). */
    fun first(): DataFrame<*, C, *> {
        // after a sort within the groups, found among the rows unsorted, without sorting them (a view of the same rows of
        // the same source)
        val from = unsorted
        val by = sortedBy
        if (from != null && by != null && !sortedAlready) return from.dataFrame.filterRows { df ->
            val groups = from.groupsOf(df)
            inOrder(df, groups, firstRowsWithin(df, groups, by))
        }
        return dataFrame.filterRows { df ->
            // the rows of each group together, in the order of the groups: where each starts
            if (order.by == GroupOrder.By.APPEARANCE) known?.boundsOf(df)?.let { bounds -> return@filterRows bounds.copyOf(bounds.size - 1) }
            groupsOf(df).let { inOrder(df, it, it.firsts) }
        }
    }

    /** The [rows] of [df], one for each of its [groups] as they first appear, in the order of the groups. */
    private fun inOrder(df: DataFrame<*, C, *>, groups: Groups, rows: IntArray): IntArray {
        if (order.by == GroupOrder.By.APPEARANCE) return rows
        val ordered = groupOrder(df, keys, groups, order)
        return IntArray(rows.size) { rows[ordered[it]] }
    }

    /**
     * The first [n] rows of each group (all the rows of a smaller one), the rows in their order (as pandas' `head` of
     * groups): after [sortBy] or [sortByDescending], those of each group together, the groups in the order they first
     * appear. `df.groupBy("city").sortByDescending("price").head(2)` is the two dearest of each city.
     */
    fun head(n: Int): DataFrame<*, C, *> {
        require(n >= 0) { "A number of rows is not negative: $n" }
        // the first few rows of each group by one column of numbers: picked from the rows unsorted, without sorting the
        // groups (the same rows in the same order: the view of the same rows of the same source)
        val from = unsorted
        val by = sortedBy
        if (from != null && by != null && n == 1 && !sortedAlready) return from.dataFrame.filterRows { df -> firstRowsWithin(df, from.groupsOf(df), by) }
        if (from != null && by != null && n <= MAXIMUM_PICKED && by.columns.size == 1) {
            val column = by.columns[0]
            if (from.dataFrame.columnSlice(column)?.column.let { it is DoubleColumn || it is IntColumn || it is LongColumn }) {
                return from.dataFrame.filterRows { df ->
                    val groups = from.groupsOf(df)
                    firstOfGroups(df, groups, column, by.descending[0], by.nullsFirst[0], n) ?: firstOfSorted(df, groups, by, n)
                }
            }
        }
        return dataFrame.filterRows { df ->
            // the rows of each group together: the first n of each, without coding the groups
            known?.boundsOf(df)?.let { bounds -> return@filterRows headOfContiguous(bounds, n) }
            val groups = groupsOf(df)
            if (groups.rowCount > 0 && ParallelGroups.worth(groups.rowCount)) return@filterRows parallelHead(groups, n)
            val taken = IntArray(groups.count)
            val kept = IntArrayList(minOf(df.rowCount.toLong(), groups.count.toLong() * n).toInt())
            for (i in groups.codes.indices) {
                val g = groups.codes[i]
                if (taken[g] < n) { taken[g]++; kept.add(i) }
            }
            kept.toIntArray()
        }
    }

    /** The last row of each group, in the order of the groups. */
    fun last(): DataFrame<*, C, *> = dataFrame.filterRows { df -> orderedGroups(df, keys, order, groupsOf(df)).rows.map { it.last() }.toIntArray() }

    /**
     * The row of each group with the smallest value of the [column] (the first of equal ones; nulls and NaN ignored, a
     * group without a value left out), in the order of the groups.
     */
    fun minBy(column: C): DataFrame<*, C, *> = extremes(column, false)

    /** The row of each group with the largest value of the [column] (as [minBy]). */
    fun maxBy(column: C): DataFrame<*, C, *> = extremes(column, true)

    private fun extremes(column: C, largest: Boolean): DataFrame<*, C, *> {
        require(dataFrame.columnIndex.contains(column)) { "No column $column" }
        return dataFrame.filterRows { df ->
            val groups = groupsOf(df)
            val best = df.extremeAddresses(column, largest, groups.codes, groups.count)
            val kept = IntArrayList(groups.count)
            for (g in groupOrder(df, keys, groups, order)) if (best[g] >= 0) kept.add(best[g])
            kept.toIntArray()
        }
    }

    /**
     * A column [into] added (or replaced) with the cumulative sums of the numbers of the [column] within each group, the
     * rows in their order (as [DataFrame.cumSum] per group: nulls left null, not adding to the sum of their group
     * unless [skipNull] is false, which makes the next sums of the group null).
     */
    fun cumSum(column: C, into: C, skipNull: Boolean = true): DataFrame<*, C, Any?> {
        require(dataFrame.columnIndex.contains(column)) { "No column $column" }
        return dataFrame.withComputedColumn(into, Double::class) { df ->
            val groups = groupsOf(df)
            val (values, nulls) = df.doublesOf(column)
            val sums = DoubleArray(groups.count)
            val broken = BooleanArray(groups.count)
            val mask = BooleanArray(values.size)
            val result = DoubleArray(values.size) { i ->
                val g = groups.codes[i]
                if ((nulls != null && nulls[i]) || broken[g]) {
                    mask[i] = true
                    if (!skipNull) broken[g] = true
                    0.0
                } else {
                    sums[g] += values[i]
                    sums[g]
                }
            }
            DoubleColumn(result, flagMask(mask))
        }
    }

    /**
     * A column [into] (the [column] itself by default) added or replaced with the values of the [column] [periods] rows
     * earlier (later if negative) within each group, the rows in their order (as [DataFrame.shift] per group: null
     * where that row is outside the group).
     */
    fun shift(column: C, periods: Int = 1, into: C = column): DataFrame<*, C, Any?> {
        require(dataFrame.columnIndex.contains(column)) { "No column $column" }
        return shifted(dataFrame, keys, column, periods, into)
    }

    /**
     * A column [into] (the [column] itself by default) added or replaced with the difference between the number of the
     * [column] in each row and the one [periods] rows earlier within its group (as [DataFrame.diff] per group).
     */
    fun diff(column: C, periods: Int = 1, into: C = column): DataFrame<*, C, Any?> {
        require(dataFrame.columnIndex.contains(column)) { "No column $column" }
        return differences(dataFrame, keys, column, periods, into)
    }

    /**
     * Statistics over a moving window of [window] rows within each group, the rows of a group in their order (as
     * [DataFrame.rolling], a window never reaching into another group).
     */
    fun rolling(window: Int, minPeriods: Int = window, center: Boolean = false): Rolling<*, C> =
        Rolling(dataFrame, keys, window, minPeriods, center)

    /**
     * The rows of each group binned by the times of the column [on] into bins of the [frequency] (as
     * [DataFrame.resample] per group: the bins of a group from its first to its last), the groups in the order of
     * their keys, as pandas' `groupby(…).resample(…)`.
     */
    fun resample(on: C, frequency: Frequency, timeZone: kotlinx.datetime.TimeZone = kotlinx.datetime.TimeZone.UTC, fillEmpty: Boolean = true): Resample<C> =
        Resample(dataFrame, keys, on, frequency, timeZone, fillEmpty)

    /** [resample] with the frequency of a pandas-like alias ([Frequency.parse]). */
    fun resample(on: C, frequency: String, timeZone: kotlinx.datetime.TimeZone = kotlinx.datetime.TimeZone.UTC, fillEmpty: Boolean = true): Resample<C> =
        resample(on, Frequency.parse(frequency), timeZone, fillEmpty)

    /** Exponentially weighted statistics within each group, each decayed on its own (as [DataFrame.ewm] per group). */
    fun ewm(
        alpha: Double? = null,
        span: Double? = null,
        com: Double? = null,
        halfLife: Double? = null,
        adjust: Boolean = true,
        ignoreNulls: Boolean = false,
        minPeriods: Int = 0,
    ): Ewm<*, C> = Ewm(dataFrame, keys, smoothing(alpha, span, com, halfLife), adjust, ignoreNulls, minPeriods)

    /** The sums of the numbers of the [columns] (all the numeric ones but the keys if none) in each group (as Long for integer columns, else Double). */
    fun sum(vararg columns: C): DataFrame<Int, C, Any?> = aggregate { numeric(columns).forEach { sum(it) } }

    /** The means of the numbers of the [columns] (all the numeric ones but the keys if none) in each group, NaN where none. */
    fun mean(vararg columns: C): DataFrame<Int, C, Any?> = aggregate { numeric(columns).forEach { mean(it) } }

    /** The smallest values of the [columns] (all the numeric ones but the keys if none) in each group (numbers, or any comparable values). */
    fun min(vararg columns: C): DataFrame<Int, C, Any?> = aggregate { numeric(columns).forEach { min(it) } }

    /** The largest values of the [columns] (all the numeric ones but the keys if none) in each group. */
    fun max(vararg columns: C): DataFrame<Int, C, Any?> = aggregate { numeric(columns).forEach { max(it) } }

    /** The medians of the numbers of the [columns] (all the numeric ones but the keys if none) in each group. */
    fun median(vararg columns: C): DataFrame<Int, C, Any?> = aggregate { numeric(columns).forEach { median(it) } }

    /** The standard deviations of the numbers of the [columns] (all the numeric ones but the keys if none) in each group (of a sample). */
    fun std(vararg columns: C): DataFrame<Int, C, Any?> = aggregate { numeric(columns).forEach { std(it) } }

    /** The number of rows of each group, in the column [into]. */
    fun count(into: C): DataFrame<Int, C, Any?> = aggregate { count(into) }

    private fun numeric(columns: Array<out C>): List<C> =
        columns.asList().ifEmpty { dataFrame.columns().filter { it !in keys && dataFrame.getColumnClass(it) in ColumnSlice.NUMERIC } }
}

/**
 * In which order the groups come (see [GroupBy]): as they first appear, by their number of rows, or by the values of
 * their keys ([columns] of them, all if null), [descending] or not.
 *
 * @author Luc Girardin
 */
internal class GroupOrder(val by: By, val descending: Boolean = false, val columns: List<Any?>? = null) {
    /** What the groups are ordered by: their first appearance, their number of rows or the values of their keys. */
    enum class By { APPEARANCE, COUNT, KEYS }

    companion object {
        val APPEARANCE = GroupOrder(By.APPEARANCE)
        val COUNT = GroupOrder(By.COUNT, descending = true)
        val COUNT_ASCENDING = GroupOrder(By.COUNT)
        val KEYS = GroupOrder(By.KEYS)
        val KEYS_DESCENDING = GroupOrder(By.KEYS, descending = true)
    }
}

/** The codes of the [groups] of the rows of [df] in the [order] wanted. */
internal fun <C> groupOrder(df: DataFrame<*, C, *>, keys: List<C>, groups: Groups, order: GroupOrder): IntArray {
    val k = groups.count
    return when (order.by) {
        GroupOrder.By.APPEARANCE -> ownRows(k)
        GroupOrder.By.COUNT -> {
            val counts = rowCounts(groups)
            // stable: equal counts in the order the groups first appear
            (if (order.descending) (0 until k).sortedByDescending { counts[it] } else (0 until k).sortedBy { counts[it] }).toIntArray()
        }
        GroupOrder.By.KEYS -> {
            // the keys of the groups sorted as rows of their own
            @Suppress("UNCHECKED_CAST")
            val by = (order.columns as List<C>?) ?: keys
            val firsts = ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, k - 1), by.map { it to df.columnAt(it, groups.firsts) })
            firsts.sortedAddresses(by, List(by.size) { order.descending }, List(by.size) { false })
        }
    }
}

/** The most rows of each group that [GroupBy.head] picks after a sort without sorting the groups. */
private const val MAXIMUM_PICKED = 16

/**
 * The first [n] rows of each of the [groups] of [df] in the [order], those of each group together, the groups in the
 * order in which they first appear: the rows sorted stably, then taken group by group.
 */
private fun <C> firstOfSorted(df: DataFrame<*, C, *>, groups: Groups, order: RowOrder<C>, n: Int): IntArray {
    val byValues = df.sortedAddresses(order.columns, order.descending, order.nullsFirst)
    val taken = IntArray(groups.count)
    for (a in byValues) if (taken[groups.codes[a]] < n) taken[groups.codes[a]]++
    val starts = IntArray(groups.count + 1)
    for (g in 0 until groups.count) starts[g + 1] = starts[g] + taken[g]
    val result = IntArray(starts[groups.count])
    taken.fill(0)
    for (a in byValues) {
        val g = groups.codes[a]
        if (taken[g] < n) result[starts[g] + taken[g]++] = a
    }
    return result
}

/**
 * The groups of the rows of a view sorted within its groups ([GroupBy.sortBy]), recorded as the view sorts them: the rows
 * of each group together, the groups in their order. Given for the view only while its rows are those recorded (the
 * same array of addresses: a change of its source sorts them again, and records them again).
 *
 * @author Luc Girardin
 */
internal class KnownGroups {
    private class Recorded(val addresses: IntArray, val bounds: IntArray) {
        var groups: Groups? = null
    }

    @kotlin.concurrent.Volatile
    private var recorded: Recorded? = null

    /** The rows of the view at the [addresses], those of group g from bounds[g] until bounds[g + 1]. */
    fun record(addresses: IntArray, bounds: IntArray) {
        recorded = Recorded(addresses, bounds)
    }

    /** The groups of the rows of [df] if they are those recorded, else null. */
    fun groupsOf(df: DataFrame<*, *, *>): Groups? {
        val r = current(df) ?: return null
        return r.groups ?: contiguousGroups(r.bounds).also { r.groups = it }
    }

    /** Where the groups of the rows of [df] start (and the last one ends), if they are those recorded, else null. */
    fun boundsOf(df: DataFrame<*, *, *>): IntArray? = current(df)?.bounds

    private fun current(df: DataFrame<*, *, *>): Recorded? {
        val addresses = df.chosenAddresses() ?: return null
        val r = recorded ?: return null
        return if (r.addresses === addresses) r else null
    }
}

/** The number of rows of each group, in the column "count". */
fun GroupBy<String>.count(): DataFrame<Int, String, Any?> = count("count")

/**
 * The aggregations of the groups, in the order they are asked for (see [GroupBy.aggregate]).
 *
 * @author Luc Girardin
 */
class GroupAggregations<C> internal constructor() {
    internal val list = ArrayList<GroupAggregation<C>>()

    private fun add(into: C, column: C?, kind: GroupAggregation.Kind) {
        list.add(GroupAggregation(into, column, kind))
    }

    /** The sum of the numbers of the [column] (Long for integers, else Double; 0 where none). */
    fun sum(column: C, into: C = column) = add(into, column, GroupAggregation.Kind.SUM)

    /** The mean of the numbers of the [column], NaN where none. */
    fun mean(column: C, into: C = column) = add(into, column, GroupAggregation.Kind.MEAN)

    /** The smallest value of the [column] (nulls and NaN ignored; null where none, NaN where a column of doubles has only NaN). */
    fun min(column: C, into: C = column) = add(into, column, GroupAggregation.Kind.MIN)

    /** The largest value of the [column] (nulls and NaN ignored; null where none, NaN where a column of doubles has only NaN). */
    fun max(column: C, into: C = column) = add(into, column, GroupAggregation.Kind.MAX)

    /** The median of the numbers of the [column], null where none. */
    fun median(column: C, into: C = column) = add(into, column, GroupAggregation.Kind.MEDIAN)

    /** The standard deviation of the numbers of the [column] (of a sample), NaN for fewer than two. */
    fun std(column: C, into: C = column) = add(into, column, GroupAggregation.Kind.STD)

    /** The value of the [column] in the first row of the group. */
    fun first(column: C, into: C = column) = add(into, column, GroupAggregation.Kind.FIRST)

    /** The number of rows of the group. */
    fun count(into: C) = add(into, null, GroupAggregation.Kind.COUNT)

    /** The number of distinct values of the [column] in the group (null one of them). */
    fun countDistinct(column: C, into: C) = add(into, column, GroupAggregation.Kind.COUNT_DISTINCT)

    /** The [percentile] (0 to 100) of the numbers of the [column], interpolated linearly; null where none. */
    fun percentile(column: C, percentile: Double, into: C) {
        require(percentile in 0.0..100.0) { "A percentile is from 0 to 100: $percentile" }
        list.add(GroupAggregation(into, column, GroupAggregation.Kind.PERCENTILE, percentile = percentile))
    }

    /** The variance of the numbers of the [column] (of a sample), NaN for fewer than two. */
    fun variance(column: C, into: C = column) = add(into, column, GroupAggregation.Kind.VARIANCE)

    /** The value of the [column] in the last row of the group. */
    fun last(column: C, into: C = column) = add(into, column, GroupAggregation.Kind.LAST)

    /** The number of distinct values of the [column] in the group, null one of them (as Polars' `n_unique`): an Int. */
    fun nUnique(column: C, into: C = column) = add(into, column, GroupAggregation.Kind.N_UNIQUE)

    /**
     * The skewness of the numbers of the [column] (nulls left out), biased by default as Polars' `skew` (m3 / m2^1.5),
     * else the adjusted Fisher-Pearson coefficient (pandas' `skew`), null for fewer than three numbers; NaN where all are equal.
     */
    fun skew(column: C, into: C = column, bias: Boolean = true) {
        list.add(GroupAggregation(into, column, GroupAggregation.Kind.SKEW, bias = bias))
    }

    /**
     * The kurtosis of the numbers of the [column] (nulls left out), as Polars' `kurtosis`: Fisher's (normal 0) unless
     * not [fisher] (Pearson's, normal 3), biased unless not [bias] (then null for fewer than four numbers).
     */
    fun kurtosis(column: C, into: C = column, fisher: Boolean = true, bias: Boolean = true) {
        list.add(GroupAggregation(into, column, GroupAggregation.Kind.KURTOSIS, bias = bias, fisher = fisher))
    }

    /** The [quantile] (from 0 to 1) of the numbers of the [column], as [method] says (see [Interpolation]); null where none. */
    fun quantile(column: C, quantile: Double, into: C = column, method: Interpolation = Interpolation.LINEAR) {
        require(quantile in 0.0..1.0) { "A quantile is from 0 to 1: $quantile" }
        // held as the quantile itself (from 0 to 1), not as a percentile
        list.add(GroupAggregation(into, column, GroupAggregation.Kind.QUANTILE, percentile = quantile, method = method))
    }

    /** The product of the numbers of the [column] (nulls left out; 1 where none): Long for integer columns, else Double. */
    fun product(column: C, into: C = column) = add(into, column, GroupAggregation.Kind.PRODUCT)

    /**
     * Pearson's correlation of the numbers of the [column] and the [other] column, over the rows of the group where both
     * have one (as Polars' `pl.corr` and DuckDB's `corr` in an aggregation): a Double, NaN for fewer than two such rows or
     * where either does not vary.
     */
    fun corr(column: C, other: C, into: C) {
        list.add(GroupAggregation(into, column, GroupAggregation.Kind.CORR, other = other))
    }

    /** What [aggregate] makes of the rows of the group (a data frame of their own), a value of the class [type]. */
    fun custom(into: C, type: kotlin.reflect.KClass<*>, aggregate: (group: DataFrame<*, C, *>) -> Any?) = custom(into, type, false, aggregate)

    /**
     * [custom], the groups aggregated in [parallel] on the JVM (each by a thread of the common fork-join pool): for an
     * [aggregate] that is safe to run on several groups at once and long enough per group to pay for it (a union of
     * geometries).
     */
    fun custom(into: C, type: kotlin.reflect.KClass<*>, parallel: Boolean, aggregate: (group: DataFrame<*, C, *>) -> Any?) {
        list.add(GroupAggregation(into, null, GroupAggregation.Kind.CUSTOM, type = type, custom = aggregate, parallel = parallel))
    }
}

/**
 * A column of the result of an aggregation of groups: the [kind] of aggregation, the [column] it is of (null for one of
 * the rows, as a count) and the column [into] which it goes.
 *
 * @author Luc Girardin
 */
class GroupAggregation<C> internal constructor(
    val into: C,
    val column: C?,
    val kind: Kind,
    internal val percentile: Double = 0.0,
    internal val type: kotlin.reflect.KClass<*>? = null,
    internal val custom: ((DataFrame<*, C, *>) -> Any?)? = null,
    internal val parallel: Boolean = false,
    internal val method: Interpolation = Interpolation.LINEAR,
    internal val bias: Boolean = true,
    internal val fisher: Boolean = true,
    /** The second column of an aggregation of two ([GroupAggregations.corr]). */
    internal val other: C? = null,
) {
    /** What is computed of the values of the group. */
    enum class Kind { SUM, MEAN, MIN, MAX, MEDIAN, STD, FIRST, COUNT, COUNT_DISTINCT, PERCENTILE, VARIANCE, CUSTOM, LAST, N_UNIQUE, SKEW, KURTOSIS, QUANTILE, PRODUCT, CORR }
}

/**
 * The groups of the rows of [df] by the [keys]: [codes] the group of each row in order of first appearance, [order]
 * the position of each group in the order wanted, [rows] the addresses of the rows of the groups in that order.
 *
 * @author Luc Girardin
 */
internal class OrderedGroups(val codes: IntArray, val order: IntArray, val rows: List<IntArray>)

internal fun <C> orderedGroups(df: DataFrame<*, C, *>, keys: List<C>, order: GroupOrder, groups: Groups = df.groups(keys)): OrderedGroups {
    val k = groups.count
    val counts = IntArray(k + 1)
    for (g in groups.codes) counts[g + 1]++
    for (g in 1..k) counts[g] += counts[g - 1]
    val sorted = IntArray(groups.codes.size)
    val fill = counts.copyOf()
    for (i in groups.codes.indices) sorted[fill[groups.codes[i]]++] = i
    val ordered = groupOrder(df, keys, groups, order)
    val positions = IntArray(k)
    ordered.forEachIndexed { position, g -> positions[g] = position }
    return OrderedGroups(groups.codes, positions, ordered.map { g -> sorted.copyOfRange(counts[g], counts[g + 1]) })
}

/** The groups of the [source] and their aggregations, computed again after any change of the [source]. */
private class GroupedDataFrame<C>(
    private val source: DataFrame<*, C, *>,
    private val keys: List<C>,
    private val aggregations: List<GroupAggregation<C>>,
    private val order: GroupOrder = GroupOrder.APPEARANCE,
) : DerivedDataFrame<Int, C, ColumnStoreDataFrame<Int, C>>(listOf(source)), ColumnarDataFrame<C>, SlicedDataFrame<C> {
    override val valuesOnly: Boolean get() = false
    override val holdsValues: Boolean get() = true

    init {
        for (a in aggregations) {
            a.column?.let { require(source.columnIndex.contains(it)) { "No column $it" } }
            a.other?.let { require(source.columnIndex.contains(it)) { "No column $it" } }
        }
        val names = keys + aggregations.map { it.into }
        require(names.toSet().size == names.size) { "The same column twice in the groups: $names (pass into to name an aggregation)" }
    }

    override fun computeLayout(): ColumnStoreDataFrame<Int, C> {
        val groups = source.groups(keys)
        val columns = ArrayList<Pair<C, DataColumn<*>>>()
        // the values of the keys of many groups, a column per thread
        if (groups.ofOneRow) for (key in keys) columns.add(key to (source.columnSlice(key)?.toDataColumn() ?: source.valuesAt(key, groups.firsts)))
        else if (keys.size > 1 && ParallelGroups.worth(groups.count)) keys.mapInParallel { key -> key to source.valuesAt(key, groups.firsts) }.forEach { columns.add(it) }
        else for (key in keys) columns.add(key to source.valuesAt(key, groups.firsts))
        val computed = aggregated(source, groups, aggregations)
        for (i in aggregations.indices) columns.add(aggregations[i].into to computed[i])
        if (order.by != GroupOrder.By.APPEARANCE && groups.count > 1) {
            val ordered = groupOrder(source, keys, groups, order)
            return ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, groups.count - 1), columns.map { (key, column) -> key to column.slice(ordered) })
        }
        return ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, groups.count - 1), columns)
    }

    override val rowIndex: UniqueIndex<Int> get() = layout.rowIndex
    override val columnIndex: UniqueIndex<C> get() = layout.columnIndex
    override fun getRowClass(row: Int): KClass<*>? = null
    override fun getColumnClass(column: C): KClass<*> = layout.getColumnClass(column)
    override fun getColumnName(column: C): String? = if (column in keys) source.getColumnName(column) else column?.toString()
    override fun getValueAt(row: Int, column: C): Any? = layout.getValueAt(row, column)
    override fun readColumn(column: C, from: Int, to: Int, into: Array<Any?>): Boolean = layout.readColumn(column, from, to, into)
    override fun readDoubles(column: C, from: Int, to: Int, into: DoubleArray): Boolean = layout.readDoubles(column, from, to, into)
    override fun columnSlice(column: C): ColumnSlice? = layout.columnSlice(column)
}

/** The columns of the [aggregations] of the [groups] of the rows of the [source], side by side where that is worth it. */
internal fun <C> aggregated(source: DataFrame<*, C, *>, groups: Groups, aggregations: List<GroupAggregation<C>>): List<DataColumn<*>> {
    // those of the numbers of each group together one after the other for a column, the ones that rearrange them last
    val computed = arrayOfNulls<DataColumn<*>>(aggregations.size)
    val numbersOf = NumbersByGroupOf()
    val byColumn = aggregations.indices.filter { aggregations[it].kind in GROUPED }
        .sortedWith(compareBy({ i -> aggregations.indexOfFirst { it.kind in GROUPED && it.column == aggregations[i].column } }, { i -> aggregations[i].kind in REARRANGING }))
    val others = aggregations.indices.filter { it !in byColumn }
    // with many rows side by side, where parallel calls nest and none calls a function of the caller's: the columns
    // computed on demand are read before, on this thread (as [sortColumns])
    val sideBySide = aggregations.size > 1 && ParallelGroups.worth(groups.rowCount) && !columnsGatheredAtOnce &&
        aggregations.none { it.kind == GroupAggregation.Kind.CUSTOM } &&
        aggregations.map { a -> listOfNotNull(a.column, a.other).map { source.columnSlice(it) } }.all { slices -> slices.none { it == null } }
    val tasks = (if (byColumn.isEmpty()) emptyList() else listOf(byColumn)) + others.map { listOf(it) }
    fun compute(task: List<Int>) { for (i in task) computed[i] = aggregate(source, groups, aggregations[i], numbersOf) }
    if (sideBySide) tasks.mapInParallel { compute(it) } else tasks.forEach { compute(it) }
    return computed.map { it!! }
}

/** The aggregations of the numbers of each group one after the other ([NumbersByGroup]), and those of them that rearrange these. */
private val REARRANGING = setOf(GroupAggregation.Kind.MEDIAN, GroupAggregation.Kind.PERCENTILE)
private val GROUPED = REARRANGING + setOf(GroupAggregation.Kind.STD, GroupAggregation.Kind.VARIANCE)

/** The values of the [column] at the rows of the [addresses], as a column of their own. */
private fun <C> DataFrame<*, C, *>.valuesAt(column: C, addresses: IntArray): DataColumn<*> {
    columnSlice(column)?.let { return it.remap(addresses).toDataColumn() }
    @Suppress("UNCHECKED_CAST")
    val frame = this as DataFrame<Any?, C, *>
    val builder = DataColumnBuilder(getColumnClass(column), addresses.size, lenient = true)
    for (a in addresses) builder.add(frame.getValueAt(frame.getRowKey(a), column))
    return builder.build()
}

/** What the function of the caller makes of each of the [count] groups of rows of the [source], those at the addresses [rowsOf] it. */
internal fun <C> customOf(source: DataFrame<*, C, *>, a: GroupAggregation<C>, count: Int, rowsOf: (group: Int) -> IntArray): DataColumn<*> {
    @Suppress("UNCHECKED_CAST")
    val frame = Unheard(source as DataFrame<Any?, C, Any?>)
    fun valueOf(group: Int): Any? = rowsOf(group).let { rows -> a.custom!!(frame.filterRows { rows }) }
    val values = if (a.parallel) (0 until count).toList().mapInParallel { valueOf(it) } else List(count) { valueOf(it) }
    return DataColumnBuilder(a.type!!, count, lenient = true).apply { for (v in values) add(v) }.build()
}

/**
 * The [source] for views that are read at once and then dropped: they do not follow it. Each view that does adds a listener,
 * which copies those that are there, so that a view for each of many groups takes as long as the square of their number.
 *
 * @author Luc Girardin
 */
private class Unheard<R, C, V>(private val source: DataFrame<R, C, V>) : DataFrame<R, C, V> by source, SlicedDataFrame<C> {
    override fun addDataFrameListener(listener: DataFrameListener<R, C>) {}
    override fun addWeakDataFrameListener(listener: DataFrameListener<R, C>) {}
    override fun columnSlice(column: C): ColumnSlice? = source.columnSlice(column)
}

private val INTEGERS: Set<KClass<*>> = setOf(Int::class, Long::class, Short::class, Byte::class)

/** Calls [action] with the index and value of every row of the [column] that holds a number. */
private inline fun <C> DataFrame<*, C, *>.forEachNumber(column: C, action: (index: Int, value: Double) -> Unit) {
    if (columnSlice(column)?.forEachDouble(action) == true) return
    val values = readValues(column)
    for (i in values.indices) {
        val v = values[i]
        if (v is Number) action(i, v.toDouble())
    }
}

/** The aggregation [a] of the rows of each of the [groups] of [source]: a value per group. */
internal fun <C> aggregate(source: DataFrame<*, C, *>, groups: Groups, a: GroupAggregation<C>, numbersOf: NumbersByGroupOf = NumbersByGroupOf()): DataColumn<*> {
    val k = groups.count
    if (groups.rowCount > 0 && ParallelGroups.worth(groups.rowCount)) parallelAggregate(source, groups, a, numbersOf)?.let { return it }
    val codes = groups.codes
    val column = a.column
    return when (a.kind) {
        GroupAggregation.Kind.COUNT -> {
            val counts = IntArray(k)
            for (g in codes) counts[g]++
            IntColumn(counts)
        }
        GroupAggregation.Kind.SUM -> {
            if (source.getColumnClass(column!!) in INTEGERS) {
                val sums = LongArray(k)
                val values = source.columnSlice(column)
                val c = values?.column
                when (c) {
                    is IntColumn -> for (i in codes.indices) { val r = values.address(i); if (r >= 0 && !c.isNull(r)) sums[codes[i]] += c.values[r].toLong() }
                    is LongColumn -> for (i in codes.indices) { val r = values.address(i); if (r >= 0 && !c.isNull(r)) sums[codes[i]] += c.values[r] }
                    else -> { val all = source.readValues(column); for (i in all.indices) (all[i] as? Number)?.let { sums[codes[i]] += it.toLong() } }
                }
                LongColumn(sums)
            } else {
                val sums = DoubleArray(k)
                source.forEachNumber(column) { i, v -> sums[codes[i]] += v }
                DoubleColumn(sums)
            }
        }
        GroupAggregation.Kind.MEAN -> {
            val sums = DoubleArray(k)
            val counts = IntArray(k)
            source.forEachNumber(column!!) { i, v -> val g = codes[i]; sums[g] += v; counts[g]++ }
            DoubleColumn(DoubleArray(k) { if (counts[it] == 0) Double.NaN else sums[it] / counts[it] })
        }
        GroupAggregation.Kind.MIN, GroupAggregation.Kind.MAX -> {
            val largest = a.kind == GroupAggregation.Kind.MAX
            val slice = source.columnSlice(column!!)
            if (slice != null && slice.column is DoubleColumn) {
                val best = DoubleArray(k)
                val seen = BooleanArray(k)
                slice.forEachDouble { i, v ->
                    val g = codes[i]
                    // a NaN only until there is a number
                    if (!seen[g] || (if (largest) v > best[g] else v < best[g]) || (best[g].isNaN() && !v.isNaN())) { best[g] = v; seen[g] = true }
                }
                DoubleColumn(best, NullMask.of(k) { !seen[it] })
            } else if (slice != null && (slice.column is IntColumn || slice.column is LongColumn)) {
                // integers compared unboxed, the result of the class of the column
                val c = slice.column
                val best = LongArray(k)
                val seen = BooleanArray(k)
                for (i in codes.indices) {
                    val r = slice.address(i)
                    if (r < 0 || c.isNull(r)) continue
                    val v = if (c is IntColumn) c.values[r].toLong() else (c as LongColumn).values[r]
                    val g = codes[i]
                    if (!seen[g] || (if (largest) v > best[g] else v < best[g])) { best[g] = v; seen[g] = true }
                }
                val nulls = if (seen.all { it }) null else NullMask.of(k) { !seen[it] }
                if (c is IntColumn) IntColumn(IntArray(k) { best[it].toInt() }, nulls) else LongColumn(best, nulls)
            } else {
                val values = source.readValues(column)
                val comparator = UniversalComparator()
                val best = arrayOfNulls<Any?>(k)
                for (i in values.indices) {
                    val v = values[i] ?: continue
                    if (v is Number && v.toDouble().isNaN()) continue
                    val g = codes[i]
                    val b = best[g]
                    if (b == null || (if (largest) comparator.compare(v, b) > 0 else comparator.compare(v, b) < 0)) best[g] = v
                }
                DataColumnBuilder(source.getColumnClass(column), k, lenient = true).addAll(best.asList()).build()
            }
        }
        GroupAggregation.Kind.MEDIAN, GroupAggregation.Kind.STD, GroupAggregation.Kind.PERCENTILE, GroupAggregation.Kind.VARIANCE -> {
            // the numbers of each group one after the other: counted, placed, then each group's selected
            val counts = IntArray(k + 1)
            source.forEachNumber(column!!) { i, _ -> counts[codes[i] + 1]++ }
            for (g in 1..k) counts[g] += counts[g - 1]
            val offsets = counts.copyOf()
            val values = DoubleArray(counts[k])
            source.forEachNumber(column) { i, v -> values[offsets[codes[i]]++] = v }
            if (a.kind == GroupAggregation.Kind.MEDIAN || a.kind == GroupAggregation.Kind.PERCENTILE) {
                val medians = DoubleArray(k)
                for (g in 0 until k) {
                    val from = counts[g]
                    val to = counts[g + 1]
                    if (to == from) continue
                    // selected in place, not sorted: as of the sorted numbers of the group
                    medians[g] = if (a.kind == GroupAggregation.Kind.PERCENTILE) percentileOf(values, from, to, a.percentile)!!
                    else medianOf(values, from, to)!!
                }
                DoubleColumn(medians, NullMask.of(k) { counts[it + 1] == counts[it] })
            } else {
                val variance = a.kind == GroupAggregation.Kind.VARIANCE
                DoubleColumn(DoubleArray(k) { g ->
                    val from = counts[g]
                    val n = counts[g + 1] - from
                    if (n < 2) Double.NaN else {
                        var mean = 0.0
                        for (j in from until from + n) mean += values[j]
                        mean /= n
                        var squares = 0.0
                        for (j in from until from + n) squares += (values[j] - mean) * (values[j] - mean)
                        if (variance) squares / (n - 1) else kotlin.math.sqrt(squares / (n - 1))
                    }
                })
            }
        }
        GroupAggregation.Kind.FIRST -> source.valuesAt(column!!, groups.firsts)
        GroupAggregation.Kind.CUSTOM -> {
            // the addresses of the rows of each group, in order
            val counts = IntArray(k + 1)
            for (g in codes) counts[g + 1]++
            for (g in 1..k) counts[g] += counts[g - 1]
            val sorted = IntArray(codes.size)
            val fill = counts.copyOf()
            for (i in codes.indices) sorted[fill[codes[i]]++] = i
            customOf(source, a, k) { g -> sorted.copyOfRange(counts[g], counts[g + 1]) }
        }
        GroupAggregation.Kind.COUNT_DISTINCT -> {
            val values = source.readValues(column!!)
            val seen = HashSet<Pair<Int, Any?>>()
            val counts = IntArray(k)
            for (i in values.indices) if (seen.add(codes[i] to values[i])) counts[codes[i]]++
            IntColumn(counts)
        }
        GroupAggregation.Kind.LAST, GroupAggregation.Kind.N_UNIQUE, GroupAggregation.Kind.SKEW, GroupAggregation.Kind.KURTOSIS,
        GroupAggregation.Kind.QUANTILE, GroupAggregation.Kind.PRODUCT, GroupAggregation.Kind.CORR -> moreAggregations(source, groups, a)
    }
}
