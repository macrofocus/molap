/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/*
 * Duplicates and the largest rows, after Polars: is_duplicated, is_unique, is_first_distinct, unique(keep=...),
 * top_k and bottom_k. On the group codes of the rows (the kernel of groupBy) and on the sort keys of the columns
 * (unboxed numbers selected without a full sort), as views that follow their data frame.
 */

/**
 * Which row of each set of duplicates [distinct] keeps: the first, the last, or none of them (only rows without duplicates).
 *
 * @author Luc Girardin
 */
enum class Keep { FIRST, LAST, NONE }

/**
 * A Boolean column [into] added (or replaced): true in the rows whose values of the [columns] (all if none) are those
 * of another row, as Polars' `is_duplicated` (null equal to null).
 */
fun <R, C> DataFrame<R, C, *>.isDuplicated(vararg columns: C, into: C): DataFrame<R, C, Any?> =
    duplicates(columns) { codes, counts, _ -> BooleanArray(codes.size) { counts[codes[it]] > 1 } }.let { withComputedColumn(into, Boolean::class, it) }

/** A Boolean column [into]: true in the rows whose values of the [columns] (all if none) no other row has, as Polars' `is_unique`. */
fun <R, C> DataFrame<R, C, *>.isUnique(vararg columns: C, into: C): DataFrame<R, C, Any?> =
    duplicates(columns) { codes, counts, _ -> BooleanArray(codes.size) { counts[codes[it]] == 1 } }.let { withComputedColumn(into, Boolean::class, it) }

/**
 * A Boolean column [into]: true in the first row of each distinct combination of values of the [columns] (all if
 * none), as Polars' `is_first_distinct`.
 */
fun <R, C> DataFrame<R, C, *>.isFirstDistinct(vararg columns: C, into: C): DataFrame<R, C, Any?> =
    duplicates(columns) { codes, _, firsts -> BooleanArray(codes.size) { firsts[codes[it]] == it } }.let { withComputedColumn(into, Boolean::class, it) }

private fun <R, C> DataFrame<R, C, *>.duplicates(
    columns: Array<out C>,
    flags: (codes: IntArray, counts: IntArray, firsts: IntArray) -> BooleanArray,
): (DataFrame<R, C, *>) -> DataColumn<*> {
    for (c in columns) require(columnIndex.contains(c)) { "No column $c" }
    val chosen = columns.asList()
    return { df ->
        val groups = df.groups(chosen.ifEmpty { df.columns().toList() })
        val counts = IntArray(groups.count)
        for (g in groups.codes) counts[g]++
        BooleanColumn(flags(groups.codes, counts, groups.firsts))
    }
}

/**
 * The rows of each distinct combination of values of the [columns] (all of them if none) that [keep] says, in their
 * order, as Polars' `unique(subset, keep, maintain_order=True)`: the first of each ([Keep.FIRST], as [distinct] of
 * columns), the last, or only the rows that have no duplicate ([Keep.NONE]).
 */
fun <R, C, V> DataFrame<R, C, V>.distinct(vararg columns: C, keep: Keep): DataFrame<R, C, V> {
    for (c in columns) require(columnIndex.contains(c)) { "No column $c" }
    val chosen = columns.asList()
    return filterRows { df ->
        val groups = df.groups(chosen.ifEmpty { df.columns().toList() })
        val codes = groups.codes
        when (keep) {
            Keep.FIRST -> groups.firsts
            Keep.LAST -> {
                val lasts = IntArray(groups.count)
                for (i in codes.indices) lasts[codes[i]] = i
                val kept = BooleanArray(codes.size)
                for (a in lasts) kept[a] = true
                val result = IntArrayList(groups.count)
                for (i in codes.indices) if (kept[i]) result.add(i)
                result.toIntArray()
            }
            Keep.NONE -> {
                val counts = IntArray(groups.count)
                for (g in codes) counts[g]++
                val result = IntArrayList()
                for (i in codes.indices) if (counts[codes[i]] == 1) result.add(i)
                result.toIntArray()
            }
        }
    }
}

/**
 * The [k] rows with the largest values of the [by] column (the smallest unless [descending]), largest first, equal
 * ones in their order; nulls only after all the values, as Polars' `top_k` (NaN the largest number). Numbers are
 * selected unboxed (the k-th found, then only k rows sorted); other values sorted as by [sortBy].
 */
fun <R, C, V> DataFrame<R, C, V>.topK(k: Int, by: C, descending: Boolean = true): DataFrame<R, C, V> {
    require(k >= 0) { "k is not negative: $k" }
    require(columnIndex.contains(by)) { "No column $by" }
    return filterRows { df -> df.topAddresses(k, by, descending) }
}

/** The [k] rows with the smallest values of the [by] column, smallest first (see [topK]), as Polars' `bottom_k`. */
fun <R, C, V> DataFrame<R, C, V>.bottomK(k: Int, by: C): DataFrame<R, C, V> = topK(k, by, descending = false)

/** The addresses of the [k] rows first in the order of the [by] column ([descending] or not), in that order. */
internal fun <C> DataFrame<*, C, *>.topAddresses(k: Int, by: C, descending: Boolean): IntArray {
    val n = rowCount
    if (k >= n) return sortedAddresses(listOf(by), listOf(descending), listOf(false))
    if (k == 0) return IntArray(0)
    val key = sortColumn(by)
    if (key !is SortColumn.Doubles && key !is SortColumn.Longs) return sortedAddresses(listOf(by), listOf(descending), listOf(false)).copyOf(k)
    val nulls = key.nulls
    // the keys of the rows with a value, smallest first in the order wanted
    val rows = IntArrayList(n)
    for (i in 0 until n) if (nulls == null || !nulls[i]) rows.add(i)
    val m = rows.size
    if (m <= k) return sortedAddresses(listOf(by), listOf(descending), listOf(false)).copyOf(k)
    val keys = LongArray(m) { j ->
        val i = rows[j]
        val bits = if (key is SortColumn.Doubles) sortableBits(key.values[i]) else (key as SortColumn.Longs).values[i] xor Long.MIN_VALUE
        // unsigned order as signed: flipped
        (if (descending) bits.inv() else bits) xor Long.MIN_VALUE
    }
    // the k-th smallest key
    val copy = keys.copyOf()
    val threshold = selectLong(copy, k - 1)
    val chosen = IntArray(k)
    val chosenKeys = LongArray(k)
    var c = 0
    for (j in 0 until m) if (keys[j] < threshold) { chosen[c] = rows[j]; chosenKeys[c++] = keys[j] xor Long.MIN_VALUE }
    for (j in 0 until m) { if (c == k) break; if (keys[j] == threshold) { chosen[c] = rows[j]; chosenKeys[c++] = keys[j] xor Long.MIN_VALUE } }
    radixSort(chosen, chosenKeys)
    return chosen
}

/** The [k]-th smallest of the [values] (from 0), the array reordered: a quickselect. */
private fun selectLong(values: LongArray, k: Int): Long {
    var lo = 0
    var hi = values.size - 1
    while (hi > lo) {
        val mid = (lo + hi) ushr 1
        if (values[mid] < values[lo]) swap(values, mid, lo)
        if (values[hi] < values[lo]) swap(values, hi, lo)
        if (values[hi] < values[mid]) swap(values, hi, mid)
        val pivot = values[mid]
        var i = lo
        var j = hi
        while (i <= j) {
            while (values[i] < pivot) i++
            while (values[j] > pivot) j--
            if (i <= j) { swap(values, i, j); i++; j-- }
        }
        if (k <= j) hi = j else if (k >= i) lo = i else return values[k]
    }
    return values[k]
}

private fun swap(values: LongArray, a: Int, b: Int) {
    val t = values[a]; values[a] = values[b]; values[b] = t
}

/**
 * The [k] rows of each group with the largest values of the [by] column (the smallest unless [descending]), largest
 * first, the groups in their order, as Polars' `group_by(...).agg(pl.all().top_k_by(by, k))` with the rows kept whole.
 */
fun <C> GroupBy<C>.topK(k: Int, by: C, descending: Boolean = true): DataFrame<*, C, *> {
    require(k >= 0) { "k is not negative: $k" }
    require(dataFrame.columnIndex.contains(by)) { "No column $by" }
    val keys = keys
    val order = order
    return dataFrame.filterRows { df ->
        val groups = df.groups(keys)
        val sorted = df.sortedAddresses(listOf(by), listOf(descending), listOf(false))
        // the rows of each group in the order of the values, then the groups in theirs
        val bounds = IntArray(groups.count + 1)
        for (g in groups.codes) bounds[g + 1]++
        for (g in 1..groups.count) bounds[g] += bounds[g - 1]
        val fill = bounds.copyOf()
        val byGroup = IntArray(sorted.size)
        for (a in sorted) byGroup[fill[groups.codes[a]]++] = a
        val result = IntArrayList()
        for (g in groupOrder(df, keys, groups, order)) {
            for (p in bounds[g] until minOf(bounds[g + 1], bounds[g] + k)) result.add(byGroup[p])
        }
        result.toIntArray()
    }
}

/** The [k] rows of each group with the smallest values of the [by] column (see [topK]). */
fun <C> GroupBy<C>.bottomK(k: Int, by: C): DataFrame<*, C, *> = topK(k, by, descending = false)
