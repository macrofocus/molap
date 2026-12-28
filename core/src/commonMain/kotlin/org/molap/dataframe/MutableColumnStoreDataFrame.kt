/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * A [ColumnStoreDataFrame] whose cells can be changed ([setValueAt]: the cells of a table edited): the column of the
 * cell copied with the new value, the others kept, so that the columns stay immutable (their statistics, and the
 * slices the views read, stay right) and a change costs a copy of one column. Tells its listeners which cell changed.
 *
 * What [DataFrame.readCsv] gives: the memory and speed of a column store, editable as the data frames held row by row
 * it replaces.
 *
 * @author Luc Girardin
 */
class MutableColumnStoreDataFrame<R, C>(initial: ColumnStoreDataFrame<R, C>) :
    AbstractMutableDataFrame<R, C, Any?>(), ColumnarDataFrame<C>, SlicedDataFrame<C> {
    /** The values now, a column store (replaced at each change). */
    var store: ColumnStoreDataFrame<R, C> = initial
        private set

    override val rowIndex: UniqueIndex<R> get() = store.rowIndex
    override val columnIndex: UniqueIndex<C> get() = store.columnIndex
    override fun getRowClass(row: R): KClass<*>? = store.getRowClass(row)
    override fun getColumnClass(column: C): KClass<*> = store.getColumnClass(column)
    override fun getColumnName(column: C): String? = store.getColumnName(column)
    override fun getValueAt(row: R, column: C): Any? = store.getValueAt(row, column)
    override fun readColumn(column: C, from: Int, to: Int, into: Array<Any?>): Boolean = store.readColumn(column, from, to, into)
    override fun readDoubles(column: C, from: Int, to: Int, into: DoubleArray): Boolean = store.readDoubles(column, from, to, into)
    override fun columnSlice(column: C): ColumnSlice? = store.columnSlice(column)

    override fun setValueAt(row: R, column: C, value: Any?) {
        val address = rowIndex.getAddress(row)
        require(address >= 0) { "No row $row" }
        if (store.getValueAt(row, column) == value) return
        store = store.withValue(address, column, value)
        notifyDataFrameChanged(DataFrameEvent(listOf(row), listOf(column), false))
    }
}

/** A column store of the same rows and columns, the value at the row [address] of the [column] replaced. */
fun <R, C> ColumnStoreDataFrame<R, C>.withValue(address: Int, column: C, value: Any?): ColumnStoreDataFrame<R, C> {
    val old = dataColumn(column)
    val replaced: DataColumn<*> = when {
        old is DoubleColumn && (value == null || value is Double) -> DoubleColumn(
            old.values.copyOf().also { if (value != null) it[address] = value },
            NullMask.of(old.size) { if (it == address) value == null else old.isNull(it) },
        )
        old is IntColumn && (value == null || value is Int) -> IntColumn(
            old.values.copyOf().also { if (value != null) it[address] = value },
            NullMask.of(old.size) { if (it == address) value == null else old.isNull(it) },
        )
        else -> DataColumnBuilder(old.type, old.size, lenient = true).apply {
            for (i in 0 until old.size) add(if (i == address) value else old[i])
        }.build()
    }
    return ColumnStoreDataFrame(rowIndex, columns().map { it to if (it == column) replaced else dataColumn(it) }, columnNames())
}
