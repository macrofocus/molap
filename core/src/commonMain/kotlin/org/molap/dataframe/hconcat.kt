/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.collection.UniversalComparator
import org.molap.index.DefaultUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/*
 * Columns side by side: hconcat (Polars' concat(how="horizontal")), toDummies (one-hot columns), and the view that
 * adds several computed columns at once (window aggregates of over, the dummies).
 */

/**
 * The columns of this data frame then those of [other], row by row (the rows of this one, with their keys), as
 * Polars' `concat(how="horizontal")` of two frames of the same height: a view of both that follows their changes. The
 * two must have as many rows and no column key in common.
 */
fun <R, C> DataFrame<R, C, *>.hconcat(other: DataFrame<*, C, *>): DataFrame<R, C, Any?> {
    require(rowCount == other.rowCount) { "Data frames of ${rowCount} and ${other.rowCount} rows side by side" }
    val common = columns().filter { other.columnIndex.contains(it) }
    require(common.isEmpty()) { "Columns in both data frames: $common (rename them first)" }
    return HConcatDataFrame(this, other)
}

private class HConcatDataFrame<R, C>(private val left: DataFrame<R, C, *>, private val right: DataFrame<*, C, *>) :
    DerivedDataFrame<R, C, UniqueIndex<C>>(listOf(left, right)), SlicedDataFrame<C>, ColumnarDataFrame<C> {
    override fun computeLayout(): UniqueIndex<C> {
        require(left.rowCount == right.rowCount) { "Data frames of ${left.rowCount} and ${right.rowCount} rows side by side" }
        return DefaultUniqueIndex((left.columns() + right.columns()).toMutableList())
    }

    override val valuesOnly: Boolean get() = true

    override val rowIndex: UniqueIndex<R> get() = left.rowIndex
    override val columnIndex: UniqueIndex<C> get() = layout
    override fun getRowClass(row: R): KClass<*>? = left.getRowClass(row)
    override fun getColumnClass(column: C): KClass<*> = if (left.columnIndex.contains(column)) left.getColumnClass(column) else right.getColumnClass(column)
    override fun getColumnName(column: C): String? = if (left.columnIndex.contains(column)) left.getColumnName(column) else right.getColumnName(column)

    override fun getValueAt(row: R, column: C): Any? {
        if (left.columnIndex.contains(column)) return left.getValueAt(row, column)
        @Suppress("UNCHECKED_CAST")
        val other = right as DataFrame<Any?, C, *>
        return other.getValueAt(other.getRowKey(left.getRowAddress(row)), column)
    }

    override fun columnSlice(column: C): ColumnSlice? = if (left.columnIndex.contains(column)) left.columnSlice(column) else right.columnSlice(column)

    override fun readColumn(column: C, from: Int, to: Int, into: Array<Any?>): Boolean {
        val source: DataFrame<*, C, *> = if (left.columnIndex.contains(column)) left else right
        columnSlice(column)?.let { slice -> for (i in from until to) into[i - from] = slice[i]; return true }
        @Suppress("UNCHECKED_CAST")
        val frame = source as DataFrame<Any?, C, *>
        for (i in from until to) into[i - from] = frame.getValueAt(frame.getRowKey(i), column)
        return true
    }
}

/**
 * The [column] replaced by a column of 0 and 1 (Ints) per distinct value of it, named by [prefix] from the value (null
 * one of them), 1 in the rows holding that value: one-hot columns, as Polars' `to_dummies` and pandas' `get_dummies`.
 * The columns ordered by the values (as pandas; Polars orders them by their names), the first left out if [dropFirst].
 * A view: the columns follow the values of the data frame.
 */
fun <R, C> DataFrame<R, C, *>.toDummies(column: C, dropFirst: Boolean = false, prefix: (Any?) -> C): DataFrame<R, C, Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    return AddedColumnsDataFrame(this, column, columnsFollowValues = true) { df ->
        val groups = df.groups(listOf(column))
        val values = df.columnAt(column, groups.firsts)
        val comparator = UniversalComparator()
        // the distinct values in their order, null last
        val order = (0 until groups.count).sortedWith { a, b ->
            val x = values[a]
            val y = values[b]
            when {
                x == null && y == null -> 0
                x == null -> 1
                y == null -> -1
                else -> comparator.compare(x, y)
            }
        }.let { if (dropFirst) it.drop(1) else it }
        val n = groups.codes.size
        order.map { g -> prefix(values[g]) to IntColumn(IntArray(n) { if (groups.codes[it] == g) 1 else 0 }) }
    }
}

/**
 * The [columns] (all if none, separately) replaced by their one-hot columns named "column_value" (with the
 * [separator]), "column_null" for null (see [toDummies]), as Polars' `to_dummies`.
 */
fun <R> DataFrame<R, String, *>.toDummies(vararg columns: String, separator: String = "_", dropFirst: Boolean = false): DataFrame<R, String, Any?> {
    var result: DataFrame<R, String, *> = this
    for (column in columns.ifEmpty { columns().toList().toTypedArray() }) {
        result = result.toDummies(column, dropFirst) { "$column$separator${it ?: "null"}" }
    }
    @Suppress("UNCHECKED_CAST")
    return result as DataFrame<R, String, Any?>
}

/**
 * The columns of the [source] with those [compute] gives for all its rows at once: a column of the key of one of the
 * source replaces it in its place, the column [replaced] (if any) is replaced by the new ones in its place, the others
 * are added at the end, in their order. Computed again after any change of the source; [columnsFollowValues] if the
 * columns themselves depend on the values (then a change of values is one of structure).
 *
 * @author Luc Girardin
 */
internal class AddedColumnsDataFrame<R, C>(
    private val source: DataFrame<R, C, *>,
    private val replaced: C?,
    private val columnsFollowValues: Boolean,
    private val compute: (DataFrame<R, C, *>) -> List<Pair<C, DataColumn<*>>>,
) : DerivedDataFrame<R, C, AddedColumnsDataFrame.Layout<C>>(listOf(source)), SlicedDataFrame<C>, ColumnarDataFrame<C> {
    /** The columns, and the values of those that are added or replaced. */
    class Layout<C>(val columns: UniqueIndex<C>, val added: Map<C, DataColumn<*>>)

    override val valuesOnly: Boolean get() = !columnsFollowValues
    override val holdsValues: Boolean get() = true
    override val sameRows: Boolean get() = true

    override fun computeLayout(): Layout<C> {
        val added = LinkedHashMap<C, DataColumn<*>>()
        for ((key, column) in compute(source)) {
            require(column.size == source.rowCount) { "${column.size} values computed for ${source.rowCount} rows" }
            require(added.put(key, column) == null) { "The column $key twice" }
        }
        val keys = ArrayList<C>()
        val placed = HashSet<C>()
        fun place(key: C) { if (placed.add(key)) keys.add(key) }
        for (c in source.columns()) {
            if (c == replaced) {
                for (key in added.keys) if (key == replaced || !source.columnIndex.contains(key)) place(key)
            } else {
                place(c)
            }
        }
        for (key in added.keys) place(key)
        return Layout(DefaultUniqueIndex(keys), added)
    }

    override val rowIndex: UniqueIndex<R> get() = source.rowIndex
    override val columnIndex: UniqueIndex<C> get() = layout.columns
    override fun getRowClass(row: R): KClass<*>? = source.getRowClass(row)
    override fun getColumnClass(column: C): KClass<*> = layout.added[column]?.type ?: source.getColumnClass(column)
    override fun getColumnName(column: C): String? = if (column in layout.added) column?.toString() else source.getColumnName(column)

    override fun getValueAt(row: R, column: C): Any? {
        val values = layout.added[column] ?: return source.getValueAt(row, column)
        val address = source.getRowAddress(row)
        return if (address < 0) null else values[address]
    }

    override fun columnSlice(column: C): ColumnSlice? = layout.added[column]?.let { ColumnSlice(it, null) } ?: source.columnSlice(column)

    override fun readColumn(column: C, from: Int, to: Int, into: Array<Any?>): Boolean {
        val slice = columnSlice(column) ?: return false
        for (i in from until to) into[i - from] = slice[i]
        return true
    }
}
