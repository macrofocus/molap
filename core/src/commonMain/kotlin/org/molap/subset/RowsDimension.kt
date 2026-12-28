/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.DataFrame

/**
 * The rows that a [source] of its own keeps in a [SubsetDataFrame] ([SubsetDataFrame.getRowsDimension]) by a question asked of
 * the whole data frame: the rectangle or the lasso of a plot over two columns, a condition computed from several columns. As
 * the question is kept and not the rows it gave, it is asked again when the data change: a row appended later is kept or left
 * out as the others are, where [SubsetDataFrame.setFilteredRows] knows only the rows it was given.
 *
 * Another question replaces the one before in one step: the listeners of the subset and of its output filter are told once, of
 * the rows that differ, and not at all when the same rows are kept.
 *
 * @author Luc Girardin
 */
interface RowsDimension<Row, Column, Value> : Dimension<Row> {
    /** Who asks the question: a plot, a component, a name. */
    val source: Any

    /**
     * Keeps the rows at the addresses that [question] gives for the unfiltered data frame, in any order; those outside of it are
     * ignored. It reads the values of the data frame that it is given and nothing that changes otherwise. The [description] says
     * in words what is kept, for the [clause].
     */
    fun keepRows(description: String? = null, question: (dataFrame: DataFrame<Row, Column, Value>) -> IntArray)

    /** Keeps every row again. */
    fun clear()
}

/**
 * The dimension of the rows that a question gives.
 *
 * @author Luc Girardin
 */
internal class DefaultRowsDimension<Row, Column, Value>(
    private val dataFrame: SubsetDataFrame<Row, Column, Value>,
    override val source: Any,
    private val filteringCallback: FilteringCallback<Row>,
) : AbstractDimension<Row>(), RowsDimension<Row, Column, Value> {
    private class Question<Row, Column, Value>(val description: String?, val ask: (DataFrame<Row, Column, Value>) -> IntArray)

    private var chosen: Question<Row, Column, Value>? = null

    /** The question whose rows are kept: not [chosen] while a change waits for the [updateTimer]. */
    private var inForce: Question<Row, Column, Value>? = null

    /** Whether the question is to be asked again before its rows are read. */
    private var isStale = false

    override var activeIndices: IntArray? = null
        get() {
            if (isStale) {
                field = ask(inForce)
                isStale = false
            }
            return field
        }
        private set

    override val hasFilter: Boolean get() = inForce != null
    override val name: String? get() = source.toString()
    override val isReducable: Boolean get() = false
    override fun reduce(otherActiveIndices: IntArray?) {}
    override fun materializeIndex() {}

    override val clause: Clause?
        get() = inForce?.let { question -> activeIndices?.let { Clause.Rows(it.size, question.description) } }

    override fun keepRows(description: String?, question: (DataFrame<Row, Column, Value>) -> IntArray): Unit = dataFrame.noticingErrors {
        chosen = Question(description, question)
        scheduleUpdateFilter()
    }

    override fun clear(): Unit = dataFrame.noticingErrors {
        if (chosen == null && inForce == null) return
        chosen = null
        scheduleUpdateFilter()
    }

    override fun filterAll() = clear()

    override fun markDirty() {
        isStale = inForce != null
    }

    internal override fun takeFilter() {
        if (inForce === chosen) return
        inForce = chosen
        activeIndices = null
        isStale = inForce != null
    }

    override fun updateFilter(): Unit = dataFrame.noticingErrors {
        updateWaits = false
        dataFrame.noticeRows()
        val question = chosen
        val oldIndices = try {
            activeIndices
        } catch (e: Exception) {
            // The question in force fails since the data changed, and must not keep another from taking its place: what is
            // known of the rows is made again
            dataFrame.isHalfway = true
            dataFrame.noticeRows()
            null
        }
        val newIndices = try {
            ask(question)
        } catch (e: Exception) {
            // A question that fails is not in force: the one before stays
            chosen = inForce
            throw e
        }
        inForce = question
        isStale = false
        activeIndices = newIndices
        if (!dataFrame.givesRows && if (oldIndices == null) newIndices == null else newIndices != null && oldIndices.contentEquals(newIndices)) return
        filteringCallback.filteringChanged(FilteringEvent(this, dataFrame.unfilteredDataFrame, object : IndicesSupplier {
            override fun get(): IntArray? = dataFrame.computeFiltered(oldIndices, newIndices)
        }, object : IndicesSupplier {
            override fun get(): IntArray? = dataFrame.computeUnfiltered(oldIndices, newIndices)
        }))
    }

    private fun ask(question: Question<Row, Column, Value>?): IntArray? {
        val unfiltered = dataFrame.unfilteredDataFrame
        return question?.let { sortedAddresses(it.ask(unfiltered), unfiltered.rowCount) }
    }
}

/** The [addresses] below [rowCount], each once and sorted: the array itself when it is so already. */
internal fun sortedAddresses(addresses: IntArray, rowCount: Int): IntArray {
    var last = -1
    var isSorted = true
    for (address in addresses) {
        if (address <= last) {
            isSorted = false
            break
        }
        last = address
    }
    if (isSorted && last < rowCount) return addresses
    val sorted = if (isSorted) addresses else addresses.sortedArray()
    val result = IntArrayBuilder(sorted.size)
    last = -1
    for (address in sorted) {
        if (address > last && address < rowCount) {
            result.add(address)
            last = address
        }
    }
    return result.toIntArray()
}
