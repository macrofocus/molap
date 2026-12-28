/*
 * Copyright (c) 2017 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.platform.lock
import org.molap.collection.*
import org.molap.filter.Filter
import org.molap.selection.MutableSelection
import org.molap.selection.SelectionEvent
import org.molap.selection.SelectionListener
import org.molap.selection.SimpleSelection
import kotlin.math.max

/**
 * The base of the dimensions whose rows are in bins: the index of the rows of each bin, their counts, and the filter by
 * bins.
 *
 * @author Luc Girardin
 */
abstract class AbstractBinningDimension<Row, Column, Value, Bin>(
    protected val dataFrame: SubsetDataFrame<Row, Column, Value>,
    private val filteringCallback: FilteringCallback<Row>,
    override val selection: MutableSelection<Row>?,
    private val operation: Operation
) : AbstractDimension<Row>(), BinningDimension<Row, Bin> {
    /**
     * How the rows of several bins are combined when filtering by them: those in all the bins, or those in any of them.
     */
    enum class Operation {
        And {
            override fun mixSortedArrays(union: IntArray?, rows: IntArray?): IntArray {
                return SortedArraySetOperations.intersectSortedArrays(union, rows)
            }
        },
        Or {
            override fun mixSortedArrays(union: IntArray?, rows: IntArray?): IntArray {
                return SortedArraySetOperations.unionSortedArrays(union, rows)
            }
        };

        /**
         * Combines the rows of the bins gone through so far, [union], with those of the next one, [rows]: sorted
         * addresses, neither null.
         */
        abstract fun mixSortedArrays(union: IntArray?, rows: IntArray?): IntArray
    }

    /** The addresses of the rows of each bin, found when first read. */
    protected var index: Map<Bin, IntArray>? = null
    get() {
        return if (field != null) {
            field
        } else {
            materializeIndex()
            field
        }
    }

    /** The [index] for a reading: not that of the rows before a change that an error stopped halfway. */
    internal val indexNow: Map<Bin, IntArray>
        get() {
            if (dataFrame.isHalfway) dataFrame.noticeRows()
            return index!!
        }
    /** The number of rows of the bin that has the most of them. */
    protected var maxValueCount = 0
    /** The number of rows of all bins, one that is in several bins counted in each. */
    protected var sumValueCount = 0
    /** The number of rows of each bin that the other dimensions filter. */
    protected var filterCounts: ObjectIntMap<Bin>?
    /** The number of selected rows of each bin. */
    protected var selectedCounts: ObjectIntMap<Bin>
    private var maxActiveCount = -1.0
    private var sumActiveCount = -1.0
    override var bins: RandomAccessIterable<Bin>? = null
        get() {
            // Not the bins of rows that are no longer there, which the densities would not find
            dataFrame.noticeRows()
            if (field == null) {
                materializeIndex()
            }
            return field!!
        }
    override var activeBins: RandomAccessIterable<Bin>? = null
        get() {
            settleCounts()
            return field
        }
    private var dirty = false

    /**
     * Whether the values, the rows or the bins changed since the [filterCounts] and the [groups] were made: they are
     * then made again when next read ([settleCounts]) or reduced, not at each change (live data).
     */
    protected var countsDirty = true

    /** The rows the other filters kept when the listeners were last told of them (null: every row). */
    protected  var otherActiveIndices: IntArray? = null

    /**
     * Whether [otherActiveIndices] is out of date: the changes of the other filters were given one by one
     * ([reduceDelta]); the subset knows the rows they keep ([SubsetDataFrame.otherActiveIndicesNow]).
     */
    protected var otherActiveStale = false

    /** [otherActiveIndices] made up to date, when the subset stops following the changes of the filters by their rows. */
    internal fun settleOtherActiveIndices() {
        if (otherActiveStale) {
            otherActiveIndices = dataFrame.otherActiveIndicesNow(this)
            otherActiveStale = false
        }
    }

    /**
     * The [filterCounts], the [groups] and what [updateActive] makes, from the rows that the other filters keep
     * ([otherActiveIndices]) and no longer from their changes; here but for the counts and the groups, which are those
     * of the subclass.
     */
    protected open fun recount(otherActiveIndices: IntArray?) {
        countsDirty = false
        updateActive()
    }

    /** The counts made again if the values, the rows or the bins changed since: before they are read. */
    protected fun settleCounts() {
        if (countsDirty || dataFrame.isHalfway) dataFrame.noticingErrors {
            dataFrame.noticeRows()
            recount(dataFrame.otherActiveIndicesNow(this))
        }
    }

    /**
     * The filter in force: the bins chosen (null: none) and whether they are left out, those of the last [updateFilter]
     * and not those of a change that still waits for the [updateTimer], of which the subset is not told.
     */
    protected var binsInForce: List<Bin>? = null
        private set
    private var inverseInForce = false

    /** From the filter in force, not its rows: they may fail to be found, and the dimension is to be removed all the same. */
    override val hasFilter: Boolean get() = binsInForce != null || inverseInForce

    override var activeIndices: IntArray? = null
        get() {
            if (dirty) {
                field = updateActiveIndices()
                dirty = false
            }
            return field
        }
    /** The groups given by [getGroup], by their reducer. */
    protected var groups: MutableMap<Reducer<Row, Bin>, Group<Row, Bin>>? = null
    /** The bins chosen, null among them (the rows without a value) as any other ([BinSelection]). */
    private val activeSelection: MutableSelection<Bin> = BinSelection(dataFrame)
    override var inverseFilter = false
        get() {
            return field
        }
        set(value) {
            if (field != value) dataFrame.noticingErrors {
                field = value
                scheduleUpdateFilter()
                // The bins chosen are the same, their meaning not: the components showing them told (no selection
                // event says it)
                notifyDimensionChanged(DimensionEvent(this, null, null))
            }
        }
    /** Whether a change of the filter is made at once, without waiting for the [updateTimer]. */
    protected var updateFilterImmediately = false

    /** Whether the subset follows the dimension: until [SubsetDataFrame.removeDimension]. */
    internal open val isFollowed: Boolean get() = true
    override val isReducable: Boolean
        get() = true

    /** Finds the [activeBins] again, with the highest and the total number of their rows. */
    protected fun updateActive() {
        var maxActiveCount = 0.0
        var sumActiveCount = 0.0
        val activeBins: RandomAccessIterable<Bin>
        if (filterCounts != null && filterCounts!!.size() > 0) {
            val list: ArrayList<Bin> = ArrayList<Bin>()
            activeBins = list.asRandomAccessIterable()
            for (key in bins!!) {
                val activeCount = getActiveDensity(key)
                maxActiveCount = max(activeCount, maxActiveCount)
                sumActiveCount += activeCount
                if (activeCount > 0) {
                    list.add(key)
                }
            }
        } else {
            maxActiveCount = maxDensity
            sumActiveCount = sumDensity
            activeBins = bins!!
        }

//        if(activeBins.size() < 1) {
//            System.out.println(column + " has not active value " + maxActiveCount + ", " + filterCounts.size());
//        }
        this.activeBins = activeBins
        this.maxActiveCount = maxActiveCount
        this.sumActiveCount = sumActiveCount
    }

    override fun getRows(bin: Bin): Iterable<Row> {
        return IndicesIterable<Row>(dataFrame.unfilteredDataFrame, object : IndicesSupplier {
            override fun get(): IntArray? {
                return indexNow[bin]
            }
        }).filter { element -> !filter!!.isFiltered(element) }
    }

    /** The filter of the rows that the dimensions leave out. */
    val filter: Filter<Row>?
        get() = dataFrame.getOutputFilter()
    override val filterExact: MutableSelection<Bin>
        get() = activeSelection

    override fun filterExact(vararg bins: Bin) {
//            long now = System.currentTimeMillis();
        filterExact.setSelectedElements(*bins)

//            System.out.println("filterExact of " + Arrays.toString(values) + " executed in " + (System.currentTimeMillis() - now) + " ms");
    }

    //    @Override
    override fun filterExactIterable(bins: Iterable<Bin>) {
        filterExact.setSelectedIterable(bins)
    }

    override fun filterAll() {
//            long now = System.currentTimeMillis();
        filterExact.clearSelection()

//            System.out.println("filterAll executed in " + (System.currentTimeMillis() - now) + " ms");
    }

    protected override fun scheduleUpdateFilter(): Unit = lock(monitor) {
        if (updateFilterImmediately) {
            updateFilter()
        } else {
            super.scheduleUpdateFilter()
        }
    }

    internal override fun takeFilter() {
        binsInForce = if (filterExact.isActive) filterExact.toList() else null
        inverseInForce = inverseFilter
        dirty = true
    }

    protected override fun updateFilter(): Unit = lock(monitor) { dataFrame.noticingErrors {
        updateWaits = false
        if (!isFollowed) {
            // Nobody to tell, and the bins may be of rows that are no longer there: found when it is followed again
            takeFilter()
            return
        }
        dataFrame.noticeRows()
        // Not computed since the filter changed (or the values): the rows it kept before are not known, the event
        // gives no rows that change, the subset recomputes from the active indices of all the dimensions. They are not
        // looked for: a filter whose rows cannot be found (a strategy that fails) can be cleared or replaced all the same
        val known = !dirty
        // What the others know of the rows is found while the filter is still that of the counts
        if (!known) dataFrame.stopFollowingChanges()
        val oldIndices = if (known) activeIndices else null
        binsInForce = if (filterExact.isActive) filterExact.toList() else null
        inverseInForce = inverseFilter
        try {
            activeIndices = updateActiveIndices()
        } catch (e: Throwable) {
            // In force although its rows are not found: those kept now are of the filter before
            dataFrame.missChange()
            dirty = true
            throw e
        }
        dirty = false
        val newIndices = activeIndices

        if (!known) {
            filteringCallback.filteringChanged(FilteringEvent<Row>(this, emptyList(), emptyList()))
            return
        }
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

    /** The number of rows in [bin]: 0 when it is no longer one of the [bins] (asked by a component that keeps those it had). */
    override fun getDensity(bin: Bin): Double {
        return (indexNow[bin]?.size ?: 0).toDouble()
    }

    override fun getActiveDensity(bin: Bin): Double {
        val activeCount = getDensity(bin) - getFilterDensity(bin)
//        assert(activeCount >= 0)
//        assert(activeCount <= getDensity(bin))
        return activeCount
    }

    override fun getFilterDensity(bin: Bin): Double {
        settleCounts()
        return filterCounts!!.get(bin).toDouble()
    }

    override fun getSelectionDensity(bin: Bin): Double {
        return selectedCounts.get(bin).toDouble()
    }

    override val maxDensity: Double
        get() {
            indexNow
            return maxValueCount.toDouble()
        }

    // If maxActiveCount has not been initialized, maxValueCount is returned
    override val maxActiveDensity: Double
        get() {
            settleCounts()

            // If maxActiveCount has not been initialized, maxValueCount is returned
            return if (maxActiveCount >= 0) maxActiveCount else maxDensity
        }
    override val sumDensity: Double
        get() {
            indexNow
            return sumValueCount.toDouble()
        }

    // If sumActiveCount has not been initialized, sumValueCount is returned
    override val sumActiveDensity: Double
        get() {
            settleCounts()

            // If sumActiveCount has not been initialized, sumValueCount is returned
            return if (sumActiveCount >= 0) sumActiveCount else sumDensity
        }

    override fun markDirty() {
        index = null
        bins = null
        activeBins = null
        maxActiveCount = 0.0
        maxValueCount = 0
        sumActiveCount = 0.0
        sumValueCount = 0
        dirty = true
        countsDirty = true
    }

    /** The rows told to the listeners ([otherActiveIndices]) are forgotten too, their addresses being those of others. */
    override fun rowsChanged() {
        otherActiveIndices = null
        otherActiveStale = false
        markDirty()
    }

    /**
     * The rows in the bins chosen ([binsInForce]; in none of them when inverted); null without a choice (every row), none
     * when inverted without a choice. A bin chosen that holds no row adds none (it made the filter keep no row, or
     * every row when inverted); inverted, the rows in none of the bins (it kept those not in all of them).
     */
    open fun updateActiveIndices(): IntArray? {
        val chosen = binsInForce ?: return if (!inverseInForce) null else IntArray(0)
        val index = index!!
        var union = IntArray(0)
        for (value in chosen) {
            val rows = index[value] ?: continue
            union = if (union.isEmpty()) rows else operation.mixSortedArrays(union, rows)
        }
        return if (!inverseInForce) union else SortedArraySetOperations.diffSortedTIntArrays(dataFrame.unfilteredDataFrame.rowCount, union)
    }

    // If the value defined by the criteria can be found in the data
    override val activeIndicesUsingArrays: IntArray?
        get() = if (filterExact.isActive) {
            val index = index
//            assert(index != null) { "Dimension \"$this\" is not indexed" }
            var union: IntArray? = null
            for (value in filterExact) {
                val rows = index!![value]

                // If the value defined by the criteria can be found in the data
                if (rows != null) {
                    union = if (union == null) {
                        rows
                    } else {
                        operation.mixSortedArrays(union, rows)
                    }
                }
            }
            union
        } else {
            null
        }

    init {
        // The bins not asked for: the subclass, which makes them, is not initialized yet (they stayed without any)
        filterCounts = ObjectIntMap(10, 0)
        selectedCounts = ObjectIntMap(10, 0)
        activeSelection.addSelectionListener(object : SelectionListener<Bin> {
            override fun selectionChanged(event: SelectionEvent<Bin>) {
                scheduleUpdateFilter()
            }
        })
    }
}