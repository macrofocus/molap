/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.platform.lock
import org.molap.dataframe.columnSlice
import org.molap.series.Series

/**
 * The dimension of a column filtered by a range of its values.
 *
 * @author Luc Girardin
 */
class DefaultOrdinalDimension<Row, Column, Value>(
    dataFrame: SubsetDataFrame<Row, Column, Value>,
    column: Column,
    filteringCallback: FilteringCallback<Row>
) : AbstractDimension<Row>(), OrdinalDimension<Row, Column, Value> {
    private val dataFrame: SubsetDataFrame<Row, Column, Value>
    private val column: Column
    private val filteringCallback: FilteringCallback<Row>
    /**
     * The rows in the range, addresses in the unfiltered data frame, sorted; null without a range. With a range on
     * a [SortedColumn] they are computed when asked ([pending]): the moves of the range give the rows that change
     * ([updateFilter]), not these.
     */
    override var activeIndices: IntArray? = null
        get() {
            pending?.let { compute ->
                field = compute()
                pending = null
            }
            return field
        }
        private set

    private var pending: (() -> IntArray)? = null

    /**
     * The places of the lists, maps and arrays of the column ([RangeOrder.placeOf]), by the address of their row, [NO_PLACE]
     * for one without; those of one text are one object. Kept for the next step of the range, as it takes longer to write
     * these texts than to compare them, until the values may have changed or there is no range.
     */
    private var places: Array<Any?>? = null
    private val placesByText = HashMap<Any, Any>()

    private fun forgetPlaces() {
        places = null
        placesByText.clear()
    }

    /** The place of the [value] in the row at this [address] of the unfiltered data frame, null if it has none. */
    private fun placeAt(address: Int, value: Any): Any? {
        if (value is Comparable<*>) return RangeOrder.placeOf(value)
        val places = places?.takeIf { address < it.size }
            ?: arrayOfNulls<Any?>(maxOf(address + 1, dataFrame.unfilteredDataFrame.rowCount)).also { places = it }
        val place = places[address] ?: (RangeOrder.placeOf(value)?.let { placesByText.getOrPut(it) { it } } ?: NO_PLACE).also { places[address] = it }
        return place.takeIf { it !== NO_PLACE }
    }

    /** The numbers of the column in their order, made on the first range of numbers (null: not made, or not numbers). */
    private var sortedColumn: SortedColumn? = null
    private var sortedColumnTried = false

    /** The range as intervals of positions in [sortedColumn], when it is followed so (else null). */
    private var intervals: IntArray? = null

    /** The range of the last [updateFilter], not that of a change that still waits for the [updateTimer]. */
    private var rangeInForce: Range<Value & Any>? = null

    private val columnPresence = ColumnPresence(dataFrame, column)

    /** Whether the column was taken away when last looked at: a range then leaves no row out. */
    private var isColumnGone = false

    /** The range that leaves rows out. */
    private val range: Range<Value & Any>?
        get() = if (isColumnGone) null else rangeInForce

    /**
     * From [from] to [to], or outside of them when they are the other way round; also beyond the one or the other when it
     * [isOpenBelow] or [isOpenAbove].
     */
    private class Range<V : Any>(val from: V, val to: V, val isOpenBelow: Boolean, val isOpenAbove: Boolean) {
        val isOfNumbers: Boolean get() = from is Number && to is Number

        /** The limits of a range [isOfNumbers]. */
        val low: Double get() = if (isOpenBelow) Double.NEGATIVE_INFINITY else (from as Number).toDouble()
        val high: Double get() = if (isOpenAbove) Double.POSITIVE_INFINITY else (to as Number).toDouble()
    }

    override var from: Value? = null
        private set
    override var to: Value? = null
        private set
    override var isOpenBelow = false
        private set
    override var isOpenAbove = false
        private set
    override val name: String?
        get() = column.toString()
    override val isReducable: Boolean
        get() = false

    override val hasFilter: Boolean
        get() = range != null

    override val clause: Clause?
        get() {
            val from = from ?: return null
            val to = to ?: return null
            // A range whose column was taken away leaves no row out
            if (columnPresence.isGone) return null
            return Clause.Interval(column, RangeOrder.limitOf(from), RangeOrder.limitOf(to))
        }

    override fun isFilteredAt(address: Int): Boolean {
        val range = range ?: return false
        val sorted = sortedColumn
        return if (intervals != null && sorted != null) {
            sorted.isFilteredAt(address, range.low, range.high)
        } else {
            activeIndices?.let { sortedIndexOf(it, address) < 0 } ?: false
        }
    }

    override fun reduce(otherActiveIndices: IntArray?) {}

    /** The values may have changed: the numbers are sorted again when next needed, the rows in the range kept until then. */
    override fun markDirty() {
        forgetPlaces()
        if (intervals != null) {
            activeIndices
            intervals = null
        }
        sortedColumn = null
        sortedColumnTried = false
    }

    /**
     * The rows in the range are found again when next needed: the addresses kept would be those of others. Every row is
     * kept if the column was taken away.
     */
    override fun rowsChanged() {
        forgetPlaces()
        intervals = null
        sortedColumn = null
        sortedColumnTried = false
        activeIndices = null
        isColumnGone = columnPresence.isGone
        pending = range?.let { { scan(it) } }
    }

    override fun refresh() {
        markDirty()
        updateFilter()
    }

    /** The range last set, null without one. */
    private val chosen: Range<Value & Any>?
        get() {
            val from = from ?: return null
            val to = to ?: return null
            @Suppress("UNCHECKED_CAST")
            return Range(RangeOrder.limitOf(from) as (Value & Any), RangeOrder.limitOf(to) as (Value & Any), isOpenBelow, isOpenAbove)
        }

    internal override fun takeFilter() {
        rangeInForce = chosen
    }

    override fun materializeIndex() {}
    override fun filterRange(from: Value, to: Value) = filterRange(from, to, isOpenBelow = false, isOpenAbove = false)

    override fun filterRange(from: Value, to: Value, isOpenBelow: Boolean, isOpenAbove: Boolean): Unit = dataFrame.noticingErrors {
        this.from = from
        this.to = to
        this.isOpenBelow = isOpenBelow
        this.isOpenAbove = isOpenAbove
        scheduleUpdateFilter()
    }

    override fun filterOut(value: Value & Any) {
        @Suppress("UNCHECKED_CAST")
        filterRange(RangeOrder.JustAbove(value) as Value, value)
    }

    override val isActive: Boolean
        get() = from == null && to == null

    override fun filterAll(): Unit = dataFrame.noticingErrors {
        from = null
        to = null
        scheduleUpdateFilter()
    }

    override fun getValue(row: Row): Value {
        return dataFrame.getValueAt(row, column)
    }

    /** The numbers of the column sorted, made once (null if the data frame gives no slice of numbers). */
    private fun sortedColumn(): SortedColumn? {
        if (!sortedColumnTried) {
            sortedColumnTried = true
            val unfiltered = dataFrame.unfilteredDataFrame
            sortedColumn = unfiltered.columnSlice(column)?.takeIf { it.size == unfiltered.rowCount }?.let { SortedColumn.of(it) }
        }
        return sortedColumn
    }

    /**
     * Tells the subset the rows that leave the range and those that enter it. A range of numbers over a column of
     * numbers is followed as intervals of its [SortedColumn]: the rows that change are found between the old and the
     * new bounds, as many as change; otherwise the rows in the range are found again ([updateActiveIndices]) and
     * compared with the previous ones.
     */
    protected override fun updateFilter(): Unit = lock(monitor) { dataFrame.noticingErrors {
        updateWaits = false
        dataFrame.noticeRows()
        val event = try {
            putInForce(chosen)
        } catch (e: Exception) {
            // A range that fails (over a column that never was) is neither in force nor told: the one before stays
            this.from = rangeInForce?.from
            this.to = rangeInForce?.to
            isOpenBelow = rangeInForce?.isOpenBelow == true
            isOpenAbove = rangeInForce?.isOpenAbove == true
            throw e
        }
        // Also told when a listener of another dimension fails (not after an error: see SubsetDataFrame.tellListeners)
        val failure = try {
            filteringCallback.filteringChanged(event)
            null
        } catch (e: Exception) {
            e
        }
        notifyRangeChanged()
        failure?.let { throw it }
    } }

    /** The [rangeInForce] is the one [chosen] once its rows are found: gives those that leave and those that enter. */
    private fun putInForce(chosen: Range<Value & Any>?): FilteringEvent<Row> {
        isColumnGone = columnPresence.isGone
        if (chosen == null) forgetPlaces()
        if (chosen == null && pending != null && intervals == null) {
            // Its rows not found since they changed: not looked for, as the values may fail. The event gives no rows that
            // change, the subset recomputes from the active indices of all the dimensions
            dataFrame.stopFollowingChanges()
            pending = null
            rangeInForce = null
            return FilteringEvent<Row>(this, emptyList(), emptyList())
        }
        val range = if (isColumnGone) null else chosen
        val numbers = range == null || range.isOfNumbers
        val sorted = if (numbers && (range != null || intervals != null)) sortedColumn() else null
        if (sorted != null) {
            val old = intervals
            val new = range?.let { sorted.intervals(it.low, it.high) }
            val (left, entered) = if (old != null || activeIndices == null) {
                // From no range or a range of the sorted column: the rows between the old and the new bounds
                sorted.delta(old, new)
            } else {
                // From rows found by going through the column (before the values changed): compared once
                val oldIndices = activeIndices
                val newIndices = new?.let { sorted.addresses(it) }
                (dataFrame.computeFiltered(oldIndices, newIndices) ?: IntArray(0)) to (dataFrame.computeUnfiltered(oldIndices, newIndices) ?: IntArray(0))
            }
            rangeInForce = chosen
            intervals = new
            activeIndices = null
            pending = if (new != null) ({ sorted.addresses(new) }) else null
            return FilteringEvent<Row>(this, dataFrame.unfilteredDataFrame, object : IndicesSupplier {
                override fun get(): IntArray = left
            }, object : IndicesSupplier {
                override fun get(): IntArray = entered
            })
        }
        val oldIndices = activeIndices
        intervals = null
        val newIndices = range?.let { scan(it) }
        rangeInForce = chosen
        activeIndices = newIndices
        return FilteringEvent<Row>(this, dataFrame.unfilteredDataFrame, object : IndicesSupplier {
            override fun get(): IntArray? {
                return dataFrame.computeFiltered(oldIndices, newIndices)
            }
        }, object : IndicesSupplier {
            override fun get(): IntArray? {
                return dataFrame.computeUnfiltered(oldIndices, newIndices)
            }
        })
    }

    /**
     * Tells the listeners of the dimension that its range changed ([from], [to]), whoever set it (a filter component,
     * an axis, a program): the components showing it follow. The event gives no rows.
     */
    private fun notifyRangeChanged() {
        notifyDimensionChanged(DimensionEvent(this, null, null))
    }

    /**
     * The addresses of the rows of the unfiltered data frame whose value lies in the range ([from] to [to] included, or
     * outside ([to], [from]) when [from] is greater), in order, or null without a range (or its column), found by going
     * through the column (the active indices are not changed). The numbers of a column held unboxed are read from its array
     * ([ColumnSlice]); the other values (dates, categories) from the slice too where the data frame gives one, else
     * cell by cell through its row keys.
     */
    fun updateActiveIndices(): IntArray? = range?.let { scan(it) }

    private fun scan(range: Range<Value & Any>): IntArray {
        val unfiltered = dataFrame.unfilteredDataFrame
        val slice = unfiltered.columnSlice(column)?.takeIf { it.size == unfiltered.rowCount }
        if (slice != null && range.isOfNumbers) {
            numbersInRange(slice, range.low, range.high)?.let { return it }
        }
        val list = IntArrayBuilder()
        val series: Series<Row, Value>? = if (slice != null) null else unfiltered.getColumn(column)!!
        // Numbers and texts have an order between them in a column of no one type only
        val isOpen = RangeOrder.isOpen(unfiltered.getColumnClass(column))
        if (slice != null) {
            for (index in 0 until slice.size) {
                val value = slice[index]
                if (value != null && inRange(index, value, range, isOpen)) list.add(index)
            }
        } else {
            for (key in series!!.keys()!!) {
                val value: Value? = series[key]
                if (value == null) continue
                val address = series.getAddress(key)
                if (inRange(address, value, range, isOpen)) list.add(address)
            }
        }
        return list.toIntArray()
    }

    /**
     * Whether the [value] in the row at this [address] lies in the range, in the [RangeOrder] if the column [isOpen], of no one type, else in the natural order
     * of its type: a value without a place in it ([RangeOrder.placeOf]), or with no order between it and the limits, is in no
     * range, nor is a NaN.
     */
    private fun inRange(address: Int, value: Any, range: Range<Value & Any>, isOpen: Boolean): Boolean {
        if (value is Number && range.isOfNumbers) {
            val dValue = value.toDouble()
            val dFrom = range.low
            val dTo = range.high
            return if (dFrom <= dTo) dValue >= dFrom && dValue <= dTo else dValue > dFrom || dValue < dTo
        }
        val place = placeAt(address, value) ?: return false
        val limits = compare(range.from, range.to, isOpen) ?: return false
        val low = compare(place, range.from, isOpen) ?: return false
        val high = compare(place, range.to, isOpen) ?: return false
        return if (limits <= 0) (low >= 0 || range.isOpenBelow) && (high <= 0 || range.isOpenAbove) else low > 0 || high < 0
    }

    private fun compare(a: Any, b: Any, isOpen: Boolean): Int? = if (!isOpen) RangeOrder.natural(a, b) else try {
        RangeOrder.compare(a, b)
    } catch (e: Exception) {
        // Of a class whose values do not all compare (amounts of two currencies)
        null
    }

    private companion object {
        /** In the place of a value that has none, once looked for. */
        val NO_PLACE = Any()
    }

    init {
        this.dataFrame = dataFrame
        this.column = column
        this.filteringCallback = filteringCallback
    }
}