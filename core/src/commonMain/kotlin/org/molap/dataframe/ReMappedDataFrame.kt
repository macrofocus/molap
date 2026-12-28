/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * Some of the rows and columns of a data frame, in an order of their own and under the same keys, as a [ReMappedRecipe]
 * gives them.
 *
 * @param R the type of row keys
 * @param C the type of column keys
 * @param V the type of values
 * @author Luc Girardin
 */
open class ReMappedDataFrame<R, C, V>(open var originalDataFrame: DataFrame<R, C, V>, recipe: ReMappedRecipe<R, C>?) :
    AbstractMutableDataFrame<R, C, V>(), MutableDataFrame<R, C, V>, SlicedDataFrame<C> {
    /** The addresses in the original data frame of the rows, for the row indexes they were computed for. */
    private var sliceAddresses: Triple<UniqueIndex<R>, UniqueIndex<R>, IntArray>? = null

    /**
     * The column of the original data frame, as a slice, at the rows of this one (their addresses there computed once
     * for the rows of both, again when either changes); null if the original gives no slice.
     */
    override fun columnSlice(column: C): ColumnSlice? {
        if (!columnIndex.contains(column)) return null
        val source = originalDataFrame
        val inner = source.columnSlice(column) ?: return null
        val rows = rowIndex
        val sourceRows = source.rowIndex
        if (rows === sourceRows) return inner
        val cached = sliceAddresses
        val addresses = if (cached != null && cached.first === rows && cached.second === sourceRows) cached.third else {
            IntArray(rows.size) { sourceRows.getAddress(rows.getKey(it)) }.also { sliceAddresses = Triple(rows, sourceRows, it) }
        }
        return inner.remap(addresses)
    }

    /** The keys of the columns, kept until the data or the recipe changes (null: not made yet). */
    var cacheColumnIndex: UniqueIndex<C>? = null
    /** The keys of the rows, kept until the data or the recipe changes (null: not made yet). */
    var cacheRowIndex: UniqueIndex<R>? = null
    override val columnIndex: UniqueIndex<C>
        get() = if (cacheColumnIndex == null) {
            if(recipe != null) {
                cacheColumnIndex = recipe?.buildColumnIndex()
                cacheColumnIndex!!
            } else {
                originalDataFrame.columnIndex
            }
        } else {
            cacheColumnIndex!!
        }
    override val rowIndex: UniqueIndex<R>
        get() = if (cacheRowIndex == null) {
            if(recipe != null) {
                cacheRowIndex = recipe?.buildRowIndex()
                cacheRowIndex!!
            } else {
                originalDataFrame.rowIndex
            }
        } else {
            cacheRowIndex!!
        }
    private var recipe: ReMappedRecipe<R, C>?
    /** Follows the original data frame, by [originalDataFrameChanged]. */
    protected val dataFrameListener: DataFrameListener<R, C> = object : DataFrameListener<R, C> {
        override fun dataFrameChanged(event: DataFrameEvent<R, C>) {
            originalDataFrameChanged(event)
        }
    }

    /** Shows the rows and columns of another data frame. */
    fun setDataFrame(dataFrame: DataFrame<R, C, V>) {
        if (originalDataFrame !== dataFrame) {
            originalDataFrame.removeDataFrameListener(dataFrameListener)
            originalDataFrame = dataFrame
            // Weakly, as in the constructor: a data frame does not keep those made over it
            originalDataFrame.addWeakDataFrameListener(dataFrameListener)
            // As when its rows change: a subset has more to make again than the rows
            originalDataFrameChanged()
        }
    }

    /** Shows the rows and columns that another [recipe] gives. */
    fun setRecipe(recipe: ReMappedRecipe<R, C>) {
        if (this.recipe !== recipe) {
            this.recipe = recipe
            invalidate()
            scheduleUpdate()
        }
    }

    /**
     * The original data frame changed: new values of the same rows and columns are passed on as they are (the rows
     * remapped stay the same); any other change remaps the rows again ([originalDataFrameChanged]).
     */
    protected open fun originalDataFrameChanged(event: DataFrameEvent<R, C>) {
        if (!event.isStructureChanged) {
            notifyDataFrameChanged(DataFrameEvent(null, event.affectedColumns, false, event.kind))
        } else {
            originalDataFrameChanged()
        }
    }

    /** The original data frame changed: the rows and columns are found again. */
    protected open fun originalDataFrameChanged() {
        invalidate()
        scheduleUpdate()
    }

    /** Forgets the keys of the rows and columns, to be made again when next read. */
    protected fun invalidate() {
        cacheRowIndex = null
        cacheColumnIndex = null
    }

    /** Has the listeners told that the data frame changed, at once. */
    protected fun scheduleUpdate() {
        updateImmediatelly()
    }

    /** Tells the listeners that the whole data frame changed. */
    protected fun updateImmediatelly() {
        notifyDataFrameChanged(DataFrameEvent(emptyList(), emptyList(), true))
    }

    override fun getRowClass(row: R): KClass<*>? {
        return originalDataFrame.getRowClass(row)
    }

    override fun getColumnClass(column: C): KClass<*> {
        return originalDataFrame.getColumnClass(column)
    }

    /** As the original data frame, for its columns. */
    override fun isAvailable(column: C): Boolean =
        !originalDataFrame.columnIndex.contains(column) || originalDataFrame.isAvailable(column)

    override fun getValueAt(row: R, column: C): V {
//        assert(getColumnIndex().contains(column)) { "Column $column doesn't exists" }
        return originalDataFrame.getValueAt(row, column)
    }

    override fun setValueAt(row: R, column: C, value: V) {
        if (originalDataFrame is MutableDataFrame) {
            (originalDataFrame as MutableDataFrame<R, C, V>).setValueAt(row, column, value)
        }
    }

//    fun getRow(row: R): Series<C, *>? {
//        return null
//    }

//    fun join(series: Series?, columns: Array<C>?): DataFrame {
//        throw IllegalStateException("Not implemented")
//    }

//    fun getRowIndex(): UniqueIndex<R>? {
//        return if (recipe != null) {
//            if (rowIndex == null) {
//                rowIndex = recipe.buildRowIndex()
//            }
//            rowIndex
//        } else {
//            //            GWT.log("rowindex: " + rowIndex);
//            originalDataFrame.getRowIndex()
//        }
//    }
//
//    fun getColumnIndex(): UniqueIndex<C>? {
//        return if (recipe != null) {
//            if (columnIndex == null) {
//                columnIndex = recipe.buildColumnIndex()
//            }
//            columnIndex
//        } else {
//            originalDataFrame.getColumnIndex()
//        }
//    }

    init {
        this.recipe = recipe
        // Null when a subclass overrides it with a property not initialized yet: that subclass listens itself
        @Suppress("SENSELESS_COMPARISON")
        val initialized = originalDataFrame != null
        if (initialized) {
            originalDataFrame.addWeakDataFrameListener(dataFrameListener)
        }
    }
}
