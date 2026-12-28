/*
 * Copyright (c) 2025 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.UniqueIndex
import kotlin.jvm.JvmOverloads
import kotlin.reflect.KClass

// The empty data frame, of no rows nor columns, stands for one of any types
/**
 * Shows another data frame, which can be replaced ([setDelegate]) while the listeners and views stay on this one.
 *
 * @author Luc Girardin
 */
class DelegatedDataFrame<R, C, V> @Suppress("UNCHECKED_CAST") @JvmOverloads constructor(delegate: DataFrame<R, C, V>? = EmptyDataFrame.instance as DataFrame<R, C, V>) :
    AbstractDataFrame<R, C, V>(), SlicedDataFrame<C> {
    override fun columnSlice(column: C): ColumnSlice? = delegate?.columnSlice(column)

    private var delegate: DataFrame<R, C, V>? = null

    /** Passes the changes of the data frame shown on to the listeners of this one. */
    val dataFrameListener: DataFrameListener<R, C> = object : DataFrameListener<R, C> {
        override fun dataFrameChanged(event: DataFrameEvent<R, C>) {
            notifyDataFrameChanged(event)
        }
    }

    init {
        setDelegate(delegate)
    }

    /** Shows another data frame, and tells the listeners. */
    fun setDelegate(delegate: DataFrame<R, C, V>?) = setDelegate(delegate, true)

    /**
     * Shows [delegate] instead, announced as a structure change, or with ![structureChanged] as new values of the same
     * rows and columns (the listeners keeping what depends on the rows: a selection, a filter, the axes of a plot).
     */
    fun setDelegate(delegate: DataFrame<R, C, V>?, structureChanged: Boolean) {
        if (this.delegate != null) {
            this.delegate!!.removeDataFrameListener(dataFrameListener)
        }

        this.delegate = delegate

        this.delegate!!.addWeakDataFrameListener(dataFrameListener)

        notifyDataFrameChanged(
            if (structureChanged) DataFrameEvent(null, null, true)
            else DataFrameEvent(null, null, false, DataFrameEvent.Kind.Updated)
        )
    }

    override fun getColumnName(c: C): String? {
        return delegate!!.getColumnName(c)
    }

    override fun getColumnClass(c: C): KClass<*> {
        return delegate!!.getColumnClass(c)
    }

    override fun getRowClass(row: R): KClass<*>? {
        return delegate!!.getRowClass(row)
    }

    override fun isAvailable(column: C): Boolean = delegate!!.isAvailable(column)

    override fun getValueAt(r: R, c: C): V {
        return delegate!!.getValueAt(r, c)
    }

    override val rowIndex: UniqueIndex<R>
        get() = delegate!!.rowIndex

    override val columnIndex: UniqueIndex<C>
        get() = delegate!!.columnIndex
}
