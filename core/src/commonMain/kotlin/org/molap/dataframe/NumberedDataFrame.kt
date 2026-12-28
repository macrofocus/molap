/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * The rows of the [source] in their order, numbered from 0, also after a change: a view. Its events tell the rows that changed, and how, as
 * long as those of the source are numbered so too.
 *
 * @author Luc Girardin
 */
internal class NumberedDataFrame<C>(private val source: DataFrame<Any?, C, Any?>) : AbstractDataFrame<Int, C, Any?>(), SlicedDataFrame<C>, ColumnarDataFrame<C> {
    private var rows: UniqueIndex<Int>? = null

    /** Whether the keys of the rows of the source are these numbers, null if that is not known since a change. */
    private var isSame: Boolean? = null

    // held here: the source only holds it weakly
    private val listener = object : DataFrameListener<Any?, C> {
        override fun dataFrameChanged(event: DataFrameEvent<Any?, C>) {
            val wasSame = isSame
            val affected = event.affectedRows
            if (event.isStructureChanged) {
                rows = null
                isSame = null
            }
            // looked at only if it matters: a filter would be computed for it
            val isKept = affected == null || affected.none() || (wasSame == true && isNumbered())
            @Suppress("UNCHECKED_CAST")
            notifyDataFrameChanged(
                DataFrameEvent(
                    if (isKept) affected as Iterable<Int>? else null, event.affectedColumns, event.isStructureChanged,
                    if (isKept) event.kind else DataFrameEvent.Kind.Changed,
                ),
            )
        }
    }

    init {
        source.addWeakDataFrameListener(listener)
        isNumbered()
    }

    override val isStill: Boolean get() = (source as? AbstractDataFrame<*, *, *>)?.isStill == true
    override val canChange: Boolean get() = source.canChange

    private fun isNumbered(): Boolean = isSame ?: source.rowIndex.isNumbered.also { isSame = it }

    override val rowIndex: UniqueIndex<Int>
        get() = rows ?: IntegerRangeUniqueIndex(0, source.rowCount - 1).also { rows = it }
    override val columnIndex: UniqueIndex<C> get() = source.columnIndex
    override fun getRowClass(row: Int): KClass<*>? = null
    override fun getColumnClass(column: C): KClass<*> = source.getColumnClass(column)
    override fun getColumnName(column: C): String? = source.getColumnName(column)
    override fun getValueAt(row: Int, column: C): Any? = source.getValueAt(if (isNumbered()) row else source.getRowKey(row), column)
    override fun isAvailable(column: C): Boolean = source.isAvailable(column)
    override fun columnSlice(column: C): ColumnSlice? = source.columnSlice(column)

    @Suppress("UNCHECKED_CAST")
    override fun readColumn(column: C, from: Int, to: Int, into: Array<Any?>): Boolean = (source as? ColumnarDataFrame<C>)?.readColumn(column, from, to, into) ?: false

    @Suppress("UNCHECKED_CAST")
    override fun readDoubles(column: C, from: Int, to: Int, into: DoubleArray): Boolean = (source as? ColumnarDataFrame<C>)?.readDoubles(column, from, to, into) ?: false
}

/** Whether these are the numbers from 0. */
private val UniqueIndex<*>.isNumbered: Boolean get() = this is IntegerRangeUniqueIndex && (size == 0 || getKey(0) == 0)
