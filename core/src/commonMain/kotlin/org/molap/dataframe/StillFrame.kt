/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * The [source] for a computation that ends before it changes: neither it nor the views of it take weak listeners, which in JavaScript
 * would keep all the steps of a computation of many ([AbstractDataFrame.isStill]).
 *
 * @param canChange whether what the [source] holds can be other values at the next such computation
 * @author Luc Girardin
 */
internal class StillFrame<R, C>(private val source: DataFrame<R, C, Any?>, override val canChange: Boolean = source.canChange) : AbstractDataFrame<R, C, Any?>(), SlicedDataFrame<C>, ColumnarDataFrame<C> {
    override val isStill: Boolean get() = true
    override val rowIndex: UniqueIndex<R> get() = source.rowIndex
    override val columnIndex: UniqueIndex<C> get() = source.columnIndex
    override fun getRowClass(row: R): KClass<*>? = source.getRowClass(row)
    override fun getColumnClass(column: C): KClass<*> = source.getColumnClass(column)
    override fun getColumnName(column: C): String? = source.getColumnName(column)
    override fun getValueAt(row: R, column: C): Any? = source.getValueAt(row, column)
    override fun isAvailable(column: C): Boolean = source.isAvailable(column)
    override fun columnSlice(column: C): ColumnSlice? = source.columnSlice(column)

    @Suppress("UNCHECKED_CAST")
    override fun readColumn(column: C, from: Int, to: Int, into: Array<Any?>): Boolean = (source as? ColumnarDataFrame<C>)?.readColumn(column, from, to, into) ?: false

    @Suppress("UNCHECKED_CAST")
    override fun readDoubles(column: C, from: Int, to: Int, into: DoubleArray): Boolean = (source as? ColumnarDataFrame<C>)?.readDoubles(column, from, to, into) ?: false
}

/** Whether the values of this data frame can be others later: see [AbstractDataFrame.canChange]. */
internal val DataFrame<*, *, *>.canChange: Boolean get() = (this as? AbstractDataFrame<*, *, *>)?.canChange != false
