/*
 * Copyright (c) 2016 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.platform.lock
import org.molap.filter.FilterEvent
import org.molap.filter.FilterListener
import org.molap.filter.MutableFilter
import org.molap.index.UniqueIndex

/**
 * The dimension of the rows themselves, filtered one by one by a [MutableFilter].
 *
 * @author Luc Girardin
 */
internal class DefaultItemsDimension<Row, Column, Value>(
    dataFrame: SubsetDataFrame<Row, Column, Value>,
    filter: MutableFilter<Row>,
    filteringCallback: FilteringCallback<Row>
) : AbstractDimension<Row>() {
    private val dataFrame: SubsetDataFrame<Row, Column, Value>
    val filter: MutableFilter<Row>
    private val filteringCallback: FilteringCallback<Row>
    override var activeIndices: IntArray? = null
        private set
    override val name: String?
        get() = "Items"
    override val isReducable: Boolean
        get() = false

    override fun reduce(otherActiveIndices: IntArray?) {}
    /**
     * The table below changed (rows added or removed: a subset of a subset whose own filter changed): the active
     * indices are addresses in it, so computed again, or the subset would keep addresses past its end.
     */
    override fun markDirty() {
        updateActiveIndices()
    }
    override fun materializeIndex() {}

    override fun filterAll(): Unit = dataFrame.noticingErrors {
        filter.clearFilter()
        scheduleUpdateFilter()
    }

    /** The rows the filter of the visual leaves through, when it filters: chosen one by one. */
    override val clause: Clause?
        get() = activeIndices?.let { Clause.Rows(it.size) }

    protected override fun updateFilter(): Unit = lock(monitor) { dataFrame.noticingErrors {
        updateWaits = false
        dataFrame.noticeRows()
        val oldIndices = activeIndices
        val newIndices = updateActiveIndices()

//        if((filtered != null && filtered.length > 0) || (unfiltered != null && unfiltered.length > 0)) {
        filteringCallback.filteringChanged(FilteringEvent<Row>(this, dataFrame.unfilteredDataFrame, object : IndicesSupplier {
            override fun get(): IntArray? {
                return dataFrame.computeFiltered(oldIndices, newIndices)
            }
        }, object : IndicesSupplier {
            override fun get(): IntArray? {
                return dataFrame.computeUnfiltered(oldIndices, newIndices)
            }
        }))
        //        }
    } }

    fun updateActiveIndices(): IntArray? {
        if (filter.isEnabled && filter.isActive) {
            val rowIndex: UniqueIndex<Row> = dataFrame.unfilteredDataFrame.rowIndex
            val list: MutableList<Int> = ArrayList<Int>()
            for (key in rowIndex.keys()) {
                if (!filter.isFiltered(key)) {
                    val index: Int = rowIndex.getAddress(key)
                    list.add(index)
                }
            }
            activeIndices = list.toIntArray()
        } else {
            activeIndices = null
        }
        return activeIndices
    }

    init {
        this.dataFrame = dataFrame
        this.filter = filter
        this.filter.addFilterListener(object : FilterListener<Row> {
            override fun filterChanged(event: FilterEvent<Row>) {
                scheduleUpdateFilter()
            }
        })
        this.filteringCallback = filteringCallback
        updateActiveIndices()
    }
}