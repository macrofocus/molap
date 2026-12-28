/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/*
 * Reshaping, after Kotlin DataFrame's pivot, pivotCounts, gather, explode, implode, split, merge and transpose. Each
 * result is a view: computed when first read (a column store), again after any change of the data frame it is made of.
 */

/**
 * The groups of the rows by their keys, as rows, and the distinct values of the [column] as columns (keys made of them
 * by [name], in the order they first appear): each cell an aggregation of the rows of its group with that value
 * ([Pivot.count], [Pivot.sum]…).
 */
fun <C> GroupBy<C>.pivot(column: C, name: (Any?) -> C): Pivot<C> = Pivot(dataFrame, keys, column, name)

/** As [pivot], the columns named by the values (their text, "null" for null). */
fun GroupBy<String>.pivot(column: String): Pivot<String> = pivot(column) { it?.toString() ?: "null" }

/** The number of rows of each group with each value of the [column] (0 where none). */
fun GroupBy<String>.pivotCounts(column: String): DataFrame<Int, String, Any?> = pivot(column).count()

/** The values of the [column] as columns, one row: the number of rows with each value. */
fun DataFrame<*, String, *>.pivotCounts(column: String): DataFrame<Int, String, Any?> = groupBy().pivotCounts(column)

/** Whether a row of each group has each value of the [column] (true or false), as Kotlin DataFrame's pivotMatches. */
fun GroupBy<String>.pivotMatches(column: String): DataFrame<Int, String, Any?> = pivot(column).matches()

/** The values of the [column] as columns, one row: true for each value (as [GroupBy.pivotMatches] of all the rows). */
fun DataFrame<*, String, *>.pivotMatches(column: String): DataFrame<Int, String, Any?> = groupBy().pivotMatches(column)

/** As [GroupBy.pivot], all the rows a single group: one row. */
fun <C> DataFrame<*, C, *>.pivot(column: C, name: (Any?) -> C): Pivot<C> = groupBy().pivot(column, name)

/** As [GroupBy.pivot], all the rows a single group: one row, the columns named by the values. */
fun DataFrame<*, String, *>.pivot(column: String): Pivot<String> = groupBy().pivot(column)

/**
 * A pivot, to aggregate (see [pivot]).
 *
 * @author Luc Girardin
 */
class Pivot<C> internal constructor(
    private val dataFrame: DataFrame<*, C, *>,
    private val keys: List<C>,
    private val column: C,
    private val name: (Any?) -> C,
) {
    init {
        require(dataFrame.columnIndex.contains(column)) { "No column $column" }
    }

    /** The number of rows of each cell, 0 where none. */
    fun count(): DataFrame<Int, C, Any?> = compute(null, GroupAggregation.Kind.COUNT)

    /** Whether each cell has a row (true or false). */
    fun matches(): DataFrame<Int, C, Any?> = compute(null, GroupAggregation.Kind.COUNT, matches = true)

    /** The sum of the numbers of [values] in each cell (null where no row). */
    fun sum(values: C): DataFrame<Int, C, Any?> = compute(values, GroupAggregation.Kind.SUM)

    /** The mean of the numbers of [values] in each cell (null where no row). */
    fun mean(values: C): DataFrame<Int, C, Any?> = compute(values, GroupAggregation.Kind.MEAN)

    /** The smallest number of [values] in each cell (nulls and NaN ignored; null where none, NaN where only NaN). */
    fun min(values: C): DataFrame<Int, C, Any?> = compute(values, GroupAggregation.Kind.MIN)

    /** The largest number of [values] in each cell (nulls and NaN ignored; null where none, NaN where only NaN). */
    fun max(values: C): DataFrame<Int, C, Any?> = compute(values, GroupAggregation.Kind.MAX)

    /** The value of [values] in the first row of each cell. */
    fun first(values: C): DataFrame<Int, C, Any?> = compute(values, GroupAggregation.Kind.FIRST)

    private fun compute(values: C?, kind: GroupAggregation.Kind, matches: Boolean = false): DataFrame<Int, C, Any?> {
        values?.let { require(dataFrame.columnIndex.contains(it)) { "No column $it" } }
        return ComputedFrame(listOf(dataFrame)) {
            val rows = dataFrame.groups(keys)
            val cols = dataFrame.groups(listOf(column))
            val g = rows.count
            val p = cols.count
            val n = dataFrame.rowCount
            val rowCodes = rows.codes
            val colCodes = cols.codes
            val columns = ArrayList<Pair<C, DataColumn<*>>>()
            for (key in keys) columns.add(key to dataFrame.columnAt(key, rows.firsts))
            // the values that name the columns only, not those of every row
            val pivotValues = dataFrame.columnAt(column, cols.firsts)
            // the rows of each cell counted in chunks, each chunk large enough to pay for the cells of its own
            val chunks = if (n > 0 && ParallelGroups.worth(n)) ParallelGroups.chunks(n, g.toLong() * p) else 1
            val counts = mergeInts(g * p, overChunks(n, chunks) { _, from, to ->
                IntArray(g * p).also { for (i in from until to) it[rowCodes[i] * p + colCodes[i]]++ }
            })
            val result: (Int) -> DataColumn<*> = when (kind) {
                GroupAggregation.Kind.COUNT -> { j ->
                    if (matches) BooleanColumn(BooleanArray(g) { counts[it * p + j] > 0 }) else IntColumn(IntArray(g) { counts[it * p + j] })
                }
                GroupAggregation.Kind.SUM, GroupAggregation.Kind.MEAN, GroupAggregation.Kind.MIN, GroupAggregation.Kind.MAX -> {
                    val (numbers, nulls) = dataFrame.doublesOf(values!!)
                    // the smallest and largest NaN until there is a number, as in groupBy
                    val acc = DoubleArray(g * p) { if (kind == GroupAggregation.Kind.MIN || kind == GroupAggregation.Kind.MAX) Double.NaN else 0.0 }
                    val seen = IntArray(g * p)
                    for (i in 0 until n) {
                        if (nulls != null && nulls[i]) continue
                        val c = rowCodes[i] * p + colCodes[i]
                        val v = numbers[i]
                        when (kind) {
                            GroupAggregation.Kind.MIN -> if (v < acc[c] || acc[c].isNaN()) acc[c] = v
                            GroupAggregation.Kind.MAX -> if (v > acc[c] || acc[c].isNaN()) acc[c] = v
                            else -> acc[c] += v
                        }
                        seen[c]++
                    }
                    { j ->
                        DoubleColumn(
                            DoubleArray(g) { val c = it * p + j; if (kind == GroupAggregation.Kind.MEAN && seen[c] > 0) acc[c] / seen[c] else acc[c] },
                            NullMask.of(g) { val c = it * p + j; if (kind == GroupAggregation.Kind.SUM) counts[c] == 0 else seen[c] == 0 },
                        )
                    }
                }
                else -> {
                    val firsts = IntArray(g * p) { -1 }
                    for (i in n - 1 downTo 0) firsts[rowCodes[i] * p + colCodes[i]] = i
                    { j -> dataFrame.columnAt(values!!, IntArray(g) { firsts[it * p + j] }) }
                }
            }
            for (j in 0 until p) columns.add(name(pivotValues[j]) to result(j))
            val names = columns.map { it.first }
            require(names.toSet().size == names.size) { "The same column twice in the pivot: $names" }
            ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, g - 1), columns)
        }
    }
}

/**
 * The [columns] turned into rows (a "melt"): for each row of the data frame, a row per column, holding the key of the
 * column in [key] and its value in [value], the other columns repeated; the cells that are null left out if [dropNulls].
 * The values keep the class of the columns if they share one; numbers of different classes (Double and Int…) become
 * doubles, as in Polars' unpivot; else they are of the class Any.
 */
fun <C> DataFrame<*, C, *>.gather(vararg columns: C, key: C, value: C, dropNulls: Boolean = false): DataFrame<Int, C, Any?> {
    for (c in columns) require(columnIndex.contains(c)) { "No column $c" }
    val gathered = columns.asList()
    return ComputedFrame(listOf(this)) {
        val n = rowCount
        val m = gathered.size
        val others = columns().filter { it !in gathered }
        val classes = gathered.map { getColumnClass(it) }.distinct()
        val valueClass = classes.singleOrNull() ?: if (classes.all { it in ColumnSlice.NUMERIC && it != Number::class }) Double::class else Any::class
        // as doubles (NaN and where null) when the values become doubles, else boxed
        val doubles = if (valueClass == Double::class) gathered.map { doublesOf(it, share = true) } else null
        val values = if (doubles == null) gathered.map { readValues(it) } else null
        fun isNull(k: Int, i: Int): Boolean =
            if (doubles != null) doubles[k].second?.get(i) == true else values!![k][i] == null
        val rows: IntArray
        val kinds: IntArray
        if (!dropNulls) {
            // a row per cell, in order: no need to look at the values
            rows = IntArray(n * m)
            kinds = IntArray(n * m)
            overRows(n, doubleChunks(n)) { from, to ->
                var r = from * m
                for (i in from until to) for (k in 0 until m) { rows[r] = i; kinds[r] = k; r++ }
            }
        } else {
            val sources = IntArrayList(n * m)
            val which = IntArrayList(n * m)
            for (i in 0 until n) {
                for (k in 0 until m) {
                    if (isNull(k, i)) continue
                    sources.add(i)
                    which.add(k)
                }
            }
            rows = sources.toIntArray()
            kinds = which.toIntArray()
        }
        val keyClass = if (gathered.all { it is String }) String::class else Any::class
        val result = ArrayList<Pair<C, DataColumn<*>>>()
        for (c in others) result.add(c to columnAt(c, rows))
        // the keys of the columns as a dictionary of their own, coded by the column of each row (a slice of a
        // dictionary has codes that no row uses too)
        @Suppress("UNCHECKED_CAST")
        result.add(key to if (keyClass == String::class && gathered.toSet().size == m) DictionaryColumn(kinds, gathered as List<String>, String::class)
            else DataColumnBuilder(keyClass, rows.size, lenient = true).apply { for (k in kinds) add(gathered[k]) }.build())
        result.add(value to if (doubles != null) {
            val out = DoubleArray(rows.size)
            if (!dropNulls) {
                // a column after the other, each into its place in the rows
                overRows(n, doubleChunks(n)) { from, to ->
                    for (k in 0 until m) {
                        val numbers = doubles[k].first
                        var r = from * m + k
                        for (i in from until to) { out[r] = numbers[i]; r += m }
                    }
                }
            } else {
                for (r in out.indices) out[r] = doubles[kinds[r]].first[rows[r]]
            }
            // no null left if they are dropped, none to look for if no column has one
            val nulls = if (dropNulls || doubles.all { it.second == null }) null
                else NullMask.of(rows.size) { r -> doubles[kinds[r]].second?.get(rows[r]) == true }
            DoubleColumn(out, nulls)
        } else {
            DataColumnBuilder(valueClass, rows.size, lenient = true).apply { for (r in rows.indices) add(values!![kinds[r]][rows[r]]) }.build()
        })
        ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, rows.size - 1), result)
    }
}

/**
 * The lists of the [column] (Iterables or arrays) spread over rows: a row per element, the other columns repeated; a
 * value that is not a list kept as it is; an empty list (or null) dropped if [dropEmpty], else a row with null.
 */
fun <C> DataFrame<*, C, *>.explode(column: C, dropEmpty: Boolean = true): DataFrame<Int, C, Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    return ComputedFrame(listOf(this)) {
        val values = readValues(column)
        val rows = IntArrayList(values.size)
        val elements = ArrayList<Any?>(values.size)
        for (i in values.indices) {
            val list: List<Any?>? = when (val v = values[i]) {
                is Iterable<*> -> v.toList()
                is Array<*> -> v.asList()
                null -> emptyList()
                else -> null
            }
            if (list == null) {
                rows.add(i); elements.add(values[i])
            } else if (list.isEmpty()) {
                if (!dropEmpty) { rows.add(i); elements.add(null) }
            } else {
                for (e in list) { rows.add(i); elements.add(e) }
            }
        }
        val addresses = rows.toIntArray()
        val elementClass = elements.firstOrNull { it != null }?.let { first -> if (elements.all { it == null || it::class == first::class }) first::class else Any::class } ?: Any::class
        ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, addresses.size - 1), columns().map { c ->
            c to if (c == column) DataColumnBuilder(elementClass, addresses.size, lenient = true).addAll(elements).build() else columnAt(c, addresses)
        })
    }
}

/**
 * The rows with the same values in the other columns made one, the values of the [columns] gathered into lists (in
 * the order of the rows), the groups in the order they first appear: the reverse of [explode].
 */
fun <C> DataFrame<*, C, *>.implode(vararg columns: C): DataFrame<Int, C, Any?> {
    for (c in columns) require(columnIndex.contains(c)) { "No column $c" }
    val imploded = columns.asList()
    return ComputedFrame(listOf(this)) {
        val others = columns().filter { it !in imploded }
        val groups = groups(others)
        val lists = imploded.associateWith { List(groups.count) { ArrayList<Any?>() } }
        for (c in imploded) {
            val values = readValues(c)
            val target = lists.getValue(c)
            for (i in values.indices) target[groups.codes[i]].add(values[i])
        }
        ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, groups.count - 1), columns().map { c ->
            c to if (c in imploded) ObjectColumn<Any?>(Array(groups.count) { lists.getValue(c)[it] }, List::class) else columnAt(c, groups.firsts)
        })
    }
}

/**
 * The texts of the [column] split by [delimiter] into the columns [into] (in its place): the parts beyond them left
 * out, those missing null; null stays null in all.
 */
fun <C> DataFrame<*, C, *>.split(column: C, delimiter: String, vararg into: C): DataFrame<Int, C, Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    require(into.isNotEmpty()) { "No column to split into" }
    return ComputedFrame(listOf(this)) {
        val values = readValues(column)
        val parts = values.map { it?.toString()?.split(delimiter) }
        val result = ArrayList<Pair<C, DataColumn<*>>>()
        for (c in columns()) {
            if (c == column) {
                into.forEachIndexed { k, key -> result.add(key to dataColumnOf(String::class, parts.map { it?.getOrNull(k) })) }
            } else {
                result.add(c to columnAt(c, ownRows(values.size)))
            }
        }
        ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, values.size - 1), result)
    }
}

/**
 * The [columns] merged into the column [into] (in the place of the first of them) by [transform] of their values in
 * each row (by default their texts joined by ", ", nulls left out).
 */
fun <C> DataFrame<*, C, *>.merge(
    vararg columns: C,
    into: C,
    type: KClass<*> = String::class,
    transform: (List<Any?>) -> Any? = { values -> values.filterNotNull().joinToString(", ") },
): DataFrame<Int, C, Any?> {
    require(columns.isNotEmpty()) { "No column to merge" }
    for (c in columns) require(columnIndex.contains(c)) { "No column $c" }
    val merged = columns.asList()
    return ComputedFrame(listOf(this)) {
        val n = rowCount
        val values = merged.map { readValues(it) }
        val result = ArrayList<Pair<C, DataColumn<*>>>()
        for (c in columns()) {
            when {
                c == merged[0] -> result.add(into to DataColumnBuilder(type, n, lenient = true).apply {
                    for (i in 0 until n) add(transform(values.map { it[i] }))
                }.build())
                c in merged -> {}
                else -> result.add(c to columnAt(c, ownRows(n)))
            }
        }
        ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, n - 1), result)
    }
}

/**
 * The data frame turned around: its columns as rows and its rows as columns, the cell of row c and column r the cell
 * of row r and column c of the data frame (a view, read from it; its columns of the class Any, named by their row key).
 */
fun <R, C, V> DataFrame<R, C, V>.transpose(): DataFrame<C, R, V> = TransposedDataFrame(this)

/** The values of the [column] at the rows of the [addresses] (-1: null), as a column of its own. */
internal fun <C> DataFrame<*, C, *>.columnAt(column: C, addresses: IntArray): DataColumn<*> {
    columnSlice(column)?.let { return it.remap(addresses).toDataColumn() }
    val values = readValues(column)
    return DataColumnBuilder(getColumnClass(column), addresses.size, lenient = true).apply {
        for (a in addresses) add(if (a < 0) null else values[a])
    }.build()
}

/**
 * A data frame computed as a whole by [compute] from its [sources], again after any change of one.
 *
 * @author Luc Girardin
 */
internal class ComputedFrame<C>(
    sources: List<DataFrame<*, *, *>>,
    private val compute: () -> ColumnStoreDataFrame<Int, C>,
) : DerivedDataFrame<Int, C, ColumnStoreDataFrame<Int, C>>(sources), ColumnarDataFrame<C>, SlicedDataFrame<C> {
    override val valuesOnly: Boolean get() = false
    override val holdsValues: Boolean get() = true

    override fun computeLayout(): ColumnStoreDataFrame<Int, C> = compute()

    override val rowIndex: UniqueIndex<Int> get() = layout.rowIndex
    override val columnIndex: UniqueIndex<C> get() = layout.columnIndex
    override fun getRowClass(row: Int): KClass<*>? = null
    override fun getColumnClass(column: C): KClass<*> = layout.getColumnClass(column)
    override fun getColumnName(column: C): String? = layout.getColumnName(column)
    override fun getValueAt(row: Int, column: C): Any? = layout.getValueAt(row, column)
    override fun readColumn(column: C, from: Int, to: Int, into: Array<Any?>): Boolean = layout.readColumn(column, from, to, into)
    override fun readDoubles(column: C, from: Int, to: Int, into: DoubleArray): Boolean = layout.readDoubles(column, from, to, into)
    override fun columnSlice(column: C): ColumnSlice? = layout.columnSlice(column)
}

private class TransposedDataFrame<R, C, V>(private val source: DataFrame<R, C, V>) : AbstractDataFrame<C, R, V>() {
    override val isStill: Boolean get() = (source as? AbstractDataFrame<*, *, *>)?.isStill == true
    override val canChange: Boolean get() = source.canChange

    // held here: the source holds it weakly
    private val listener = object : DataFrameListener<R, C> {
        override fun dataFrameChanged(event: DataFrameEvent<R, C>) {
            notifyDataFrameChanged(DataFrameEvent(event.affectedColumns, event.affectedRows, event.isStructureChanged, event.kind))
        }
    }

    init {
        source.addWeakDataFrameListener(listener)
    }

    override val rowIndex: UniqueIndex<C> get() = source.columnIndex
    override val columnIndex: UniqueIndex<R> get() = source.rowIndex
    override fun getRowClass(row: C): KClass<*>? = source.getColumnClass(row)
    override fun getColumnClass(column: R): KClass<*> = Any::class
    override fun getColumnName(column: R): String? = column?.toString()
    override fun getValueAt(row: C, column: R): V = source.getValueAt(column, row)
}
