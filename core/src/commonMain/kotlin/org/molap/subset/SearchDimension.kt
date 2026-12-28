/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.search.TextIndex

/**
 * The search box of a [SubsetDataFrame] ([SubsetDataFrame.getSearchDimension]): the rows that a text matches in a
 * [TextIndex] of the unfiltered data frame (its rows numbered by their addresses), kept with those the other dimensions
 * keep, as theirs: the counts of the facets (categorical and other binning dimensions) follow the search, and the
 * search the facets. Its clause is a [Clause.Search].
 *
 * @author Luc Girardin
 */
interface SearchDimension<Row> : Dimension<Row> {
    /** The text searched, null when none. */
    val text: String?

    /** The index searched, null when none. */
    val index: TextIndex?

    /**
     * Keeps the rows that [text] matches in [index] (all of them when it has no word, or is null). The index is of the
     * unfiltered data frame, by address; rows beyond the data frame are ignored.
     */
    fun search(text: String?, index: TextIndex)

    /** Keeps every row again. */
    fun clear()
}

/**
 * The dimension of the rows that match a searched text, found with a [TextIndex].
 *
 * @author Luc Girardin
 */
internal class DefaultSearchDimension<Row, Column, Value>(
    private val dataFrame: SubsetDataFrame<Row, Column, Value>,
    private val filteringCallback: FilteringCallback<Row>,
) : AbstractDimension<Row>(), SearchDimension<Row> {
    override var text: String? = null
        private set
    override var index: TextIndex? = null
        private set
    override var activeIndices: IntArray? = null
        private set
    override val name: String?
        get() = "Search"
    override val isReducable: Boolean
        get() = false

    /** The text and the index of the last [updateFilter]: not those of a search that still waits for the [updateTimer]. */
    private var textInForce: String? = null
    private var indexInForce: TextIndex? = null

    override val clause: Clause?
        get() {
            val t = text ?: return null
            val i = index ?: return null
            return if (activeIndices != null) Clause.Search(t, i.columns) else null
        }

    override fun search(text: String?, index: TextIndex): Unit = dataFrame.noticingErrors {
        this.text = text
        this.index = index
        scheduleUpdateFilter()
    }

    override fun clear(): Unit = dataFrame.noticingErrors {
        if (text == null && index == null && activeIndices == null) return
        text = null
        index = null
        scheduleUpdateFilter()
    }

    override fun filterAll() = clear()

    override fun reduce(otherActiveIndices: IntArray?) {}

    /** The table below changed: the rows matched kept, but none beyond its end (the caller indexes it again). */
    override fun markDirty() {
        activeIndices = computeActiveIndices()
    }

    override fun materializeIndex() {}

    internal override fun takeFilter() {
        textInForce = text
        indexInForce = index
    }

    override fun updateFilter(): Unit = dataFrame.noticingErrors {
        updateWaits = false
        dataFrame.noticeRows()
        val oldIndices = activeIndices
        takeFilter()
        val newIndices = computeActiveIndices()
        if (!dataFrame.givesRows && if (oldIndices == null) newIndices == null else newIndices != null && oldIndices.contentEquals(newIndices)) return
        activeIndices = newIndices
        filteringCallback.filteringChanged(FilteringEvent(this, dataFrame.unfilteredDataFrame, object : IndicesSupplier {
            override fun get(): IntArray? = dataFrame.computeFiltered(oldIndices, newIndices)
        }, object : IndicesSupplier {
            override fun get(): IntArray? = dataFrame.computeUnfiltered(oldIndices, newIndices)
        }))
    }

    private fun computeActiveIndices(): IntArray? {
        val rows = indexInForce?.matches(textInForce) ?: return null
        val n = dataFrame.unfilteredDataFrame.rowCount
        if (rows.isEmpty() || rows[rows.size - 1] < n) return rows
        var end = rows.size
        while (end > 0 && rows[end - 1] >= n) end--
        return rows.copyOf(end)
    }
}
