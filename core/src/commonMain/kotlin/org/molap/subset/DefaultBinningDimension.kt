/*
 * Copyright (c) 2016 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.platform.lock
import org.molap.collection.asRandomAccessIterable
import org.molap.selection.MutableSelection
import org.molap.selection.Selection
import org.molap.selection.SelectionEvent
import org.molap.selection.SelectionListener

/**
 * The dimension whose rows are each in a single bin, found by a strategy; it also counts the selected rows of each bin.
 *
 * @author Luc Girardin
 */
open class DefaultBinningDimension<Row, Column, Value, Bin>(
    dataFrame: SubsetDataFrame<Row, Column, Value>,
    private val column: Column,
    filteringCallback: FilteringCallback<Row>,
    selection: MutableSelection<Row>?,
    binningStrategy: SingleBinningDimension.SingleBinningStrategy<Row, Bin>?
) : AbstractBinningDimension<Row, Column, Value, Bin>(dataFrame, filteringCallback, selection, Operation.Or),
    CategoricalDimension<Row, Column, Bin> {

    private val selectionListener: SelectionListener<Row> = object : SelectionListener<Row> {
        override fun selectionChanged(event: SelectionEvent<Row>): Unit = dataFrame.noticingErrors {
            // The strategy of the dimension, not the parameter of the constructor (null for the categorical
            // dimensions, which set theirs after): with it, the selected counts were never updated
            if (this@DefaultBinningDimension.binningStrategy != null) {
                // Else all of them, when they are next read: it fails then if the strategy does, not here, where the other
                // listeners of the selection are still to be told
                try {
                    if (countedSelected != null) countSelected(event.model, event.affected)
                } catch (e: Exception) {
                    countedSelected = null
                }
                notifySelectedCountChanged()
            }
        }
    }

    /**
     * Whether the row at each address is one of those of the [selectedCounts]; null when they are to be counted again, at
     * the next reading. A row is so counted once, also when a listener told of the selection before this one read them.
     */
    private var countedSelected: BooleanArray? = null

    /** The [selectedCounts] with those of the [rows] that are now selected, without the others. */
    private fun countSelected(selection: Selection<Row>, rows: Iterable<Row>) {
        val strategy = strategy ?: return
        val rowIndex = dataFrame.unfilteredDataFrame.rowIndex
        val counted = countedSelected ?: BooleanArray(rowIndex.size).also {
            selectedCounts.clear()
            countedSelected = it
        }
        try {
            for (row in rows) {
                // Not a row that the data frame below leaves out, or that it has just been given
                if (!rowIndex.contains(row)) continue
                val address = rowIndex.getAddress(row)
                val selected = selection.isSelected(row)
                if (address < counted.size && counted[address] != selected && strategy.isBinnable(row)) {
                    counted[address] = selected
                    val bin = strategy.rowToBin(row)
                    if (selected) selectedCounts.adjustOrPutValue(bin, 1, 1) else selectedCounts.adjustValue(bin, -1)
                }
            }
        } catch (e: Throwable) {
            // Left halfway, as the strategy failed: all of them again at the next reading
            countedSelected = null
            throw e
        }
    }

    override fun getSelectionDensity(bin: Bin): Double {
        // Those counted before the column was taken away are of bins that are no more
        if (strategy == null) return 0.0
        val selection = selection
        if (dataFrame.isHalfway) dataFrame.noticeRows()
        if (countedSelected == null && selection != null) countSelected(selection, selection)
        return super.getSelectionDensity(bin)
    }

    /** The [SubsetDataFrame.rowsVersion] when the subset stopped following the dimension. */
    private var rowsLeft = 0

    /**
     * Whether the subset follows the dimension ([SubsetDataFrame.removeDimension]). Only then is it told of the [selection],
     * which would keep it otherwise. The data may have changed when it is followed again: the listeners are then told of the
     * rows that changed since they were last told, unless the rows are others.
     */
    override var isFollowed = true
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                if (rowsLeft == dataFrame.rowsVersion) markDirty() else rowsChanged()
                selection?.addSelectionListener(selectionListener)
            } else {
                rowsLeft = dataFrame.rowsVersion
                selection?.removeSelectionListener(selectionListener)
            }
        }

    init {
        if (selection != null) {
            selection.addSelectionListener(selectionListener)
        }
    }

    override var binningStrategy: SingleBinningDimension.SingleBinningStrategy<Row, Bin>? = binningStrategy
        set(value) {
            if (field !== value) dataFrame.noticingErrors {
                updateFilterImmediately = true
                // Replaced to the end also when a listener told of the clearing fails
                var failure: Exception? = null
                try {
                    try {
                        filterAll()
                        // Also a clearing that waits for the timer: the bins in force are no more
                        if (binsInForce != null) updateFilter()
                    } catch (e: Exception) {
                        failure = e
                    }
                    field = value

                    // Make sure the index exists
//            getIndex();
                    markDirty()
                    // Bins that a listener told of the clearing chose: of the new strategy now
                    try {
                        if (binsInForce != null) updateFilter()
                    } catch (e: Exception) {
                        if (failure == null) failure = e
                    }
                    //            updateFilter();
                } finally {
                    updateFilterImmediately = false
                }
                // ToDo: Not clear what event should be sent
                notifyDimensionChanged(DimensionEvent<Row>(this, null, null))
                //            notifySelectedCountChanged();
                failure?.let { throw it }
            }
        }

    /** Whether the bins are those of the values of the [column]: none, and no row left out, once it is taken away. */
    internal open val binsColumn: Boolean get() = false

    private val columnPresence = ColumnPresence(dataFrame, column)

    /** Whether the [column] was taken away, for a dimension that bins its values. */
    internal val isColumnGone: Boolean get() = binsColumn && columnPresence.isGone

    /** The [binningStrategy] that the rows are given to, null when there is nothing to bin. */
    private val strategy: SingleBinningDimension.SingleBinningStrategy<Row, Bin>? get() = if (isColumnGone) null else binningStrategy

    override fun updateActiveIndices(): IntArray? = if (isColumnGone) null else super.updateActiveIndices()

    override val name: String?
        get() = column.toString()

    override fun containsBin(bin: Bin): Boolean {
        return indexNow.containsKey(bin)
    }

    /** The bin of [row]. Fails when there is none to give: without a binning strategy, or once the column is taken away. */
    override fun getBin(row: Row): Bin {
        return rowToBin(row)
    }

    override fun getBins(row: Row): Iterable<Bin>? {
        // No bins until the binning strategy has been defined (for example before a clustering has been performed), nor
        // once the column is taken away
        val strategy = strategy ?: return null
        return listOf(strategy.rowToBin(row))
    }

    /** The bin of the [row], found by the strategy. */
    protected fun rowToBin(row: Row): Bin {
//        return if (binningStrategy != null) {
        return binningStrategy!!.rowToBin(row)
//        } else {
//             ToDO: Probably a bad design to return null in this case
//            null
//        }
    }

    /** The column binned. */
    protected val binnedColumn: Column get() = column

    /** The bins chosen, in the order they were chosen. */
    protected fun chosenBins(): List<Bin> = filterExact.toList()

    override val clause: Clause?
        get() = when {
            isColumnGone -> null
            filterExact.isActive -> Clause.Bins(column, chosenBins(), inverseFilter)
            inverseFilter -> Clause.Values(column, emptyList())
            else -> null
        }

    /**
     * Whether a reduce has been made since the values, the rows or the bins changed: until then the counts of the bins
     * and the rows told to the listeners are not those of the other filters, and a change of them is not enough
     * ([reduceDelta]).
     */
    private var reducedSinceChange = false

    override fun markDirty() {
        countAgain()
        super.markDirty()
        countedSelected = null
    }

    /**
     * The counts are made again when next needed. The rows told to the listeners until now are found while the subset still
     * knows them: the next reduce tells what changed since.
     */
    private fun countAgain() {
        settleOtherActiveIndices()
        countsDirty = true
        reducedSinceChange = false
    }

    override fun reduce(otherActiveIndices: IntArray?): Unit = lock(monitor) {
        countReduced(otherActiveIndices)?.invoke()
    }

    /**
     * What [reduce] does, but the listeners are told by the function returned (null: nothing to tell), which then throws
     * what the counting threw, if it failed (a reducer).
     */
    internal fun countReduced(otherActiveIndices: IntArray?): (() -> Unit)? = lock(monitor) { countOthers(otherActiveIndices) }

    private fun countOthers(otherActiveIndices: IntArray?): (() -> Unit)? {
        if (strategy != null) {
            // After changes given one by one (reduceDelta), the rows the others keep are those of the subset now
            val oldIndices: IntArray? = if (otherActiveStale) dataFrame.otherActiveIndicesNow(this) else this.otherActiveIndices
            otherActiveStale = false
            val counted = reducedSinceChange
            reducedSinceChange = true
            this.otherActiveIndices = otherActiveIndices
            if (otherActiveIndices != null) {
                val filtered: IntArray? = dataFrame.computeFiltered(oldIndices, otherActiveIndices)
                val unfiltered: IntArray? = dataFrame.computeUnfiltered(oldIndices, otherActiveIndices)
                val failure = failureOf { if (counted) count(filtered, unfiltered) else recount(otherActiveIndices) }
                return telling(filtered, unfiltered, failure)
            } else {
                val failure = failureOf {
                    if (counted) {
                        filterCounts!!.clear()
                        if (groups != null) {
                            for (group in groups!!.values) {
                                group.reset()
                            }
                        }
                        updateActive()
                    } else {
                        recount(null)
                    }
                }
                return telling(
                    IndicesIterable(dataFrame.unfilteredDataFrame, object : IndicesSupplier {
                        override fun get(): IntArray? {
                            return dataFrame.computeFiltered(oldIndices, otherActiveIndices)
                        }
                    }),
                    IndicesIterable(dataFrame.unfilteredDataFrame, object : IndicesSupplier {
                        override fun get(): IntArray? {
                            return dataFrame.computeUnfiltered(oldIndices, otherActiveIndices)
                        }
                    }),
                    failure
                )
            }
        }
        missChange()
        return null
    }

    /**
     * A change is not counted, without a [strategy] to do it (perhaps for a while) or as the rows that another filter keeps
     * are not found: all is counted again when next needed.
     */
    internal fun missChange() {
        countsDirty = true
        reducedSinceChange = false
    }

    /** What [counting] threw, if it did: the counts that it left halfway are made again when next needed. */
    private inline fun failureOf(counting: () -> Unit): Throwable? = try {
        counting()
        null
    } catch (e: Exception) {
        countAgain()
        e
    }

    private fun telling(filtered: IntArray?, unfiltered: IntArray?, failure: Throwable?): () -> Unit =
        telling(IndicesIterable(dataFrame.unfilteredDataFrame, filtered), IndicesIterable(dataFrame.unfilteredDataFrame, unfiltered), failure)

    private fun telling(filtered: Iterable<Row>, unfiltered: Iterable<Row>, failure: Throwable?): () -> Unit {
        val rows = dataFrame.rowsVersion
        return {
            // Not those of addresses that are of other rows by now, a listener told before having changed them
            val same = rows == dataFrame.rowsVersion
            notifyDimensionChanged(DimensionEvent<Row>(this, if (same) filtered else null, if (same) unfiltered else null))
            failure?.let { throw it }
        }
    }

    override fun reduceDelta(filtered: IntArray, unfiltered: IntArray): Unit = lock(monitor) {
        countDelta(filtered, unfiltered)?.invoke()
    }

    /**
     * What [reduceDelta] does, but the listeners are told by the function returned (null: nothing to tell): once every
     * dimension has counted the change, as a listener may read them, or change another filter.
     */
    internal fun countDelta(filtered: IntArray, unfiltered: IntArray): (() -> Unit)? = lock(monitor) {
        if (strategy == null) {
            missChange()
            return null
        }
        if (!reducedSinceChange) return countReduced(dataFrame.otherActiveIndicesNow(this))
        otherActiveStale = true
        telling(filtered, unfiltered, failureOf { count(filtered, unfiltered) })
    }

    protected override fun recount(otherActiveIndices: IntArray?) {
        index
        countsDirty = false
        failureOf {
            filterCounts!!.clear()
            groups?.values?.forEach { (it as DefaultGroup<Row, Bin>).fill(dataFrame.unfilteredDataFrame, strategy) }
            // Every row counted, then those that the other filters leave out taken away
            count(dataFrame.computeFiltered(null, otherActiveIndices), null)
        }?.let { throw it }
    }

    /** The bin of each row of the unfiltered data frame (a position in [binList], -1: none), from [index]. */
    private var binOfAddress: IntArray? = null
    private var binList: List<Bin> = emptyList()
    private var binOfAddressIndex: Map<Bin, IntArray>? = null

    private fun binOfAddress(): IntArray {
        val index = index!!
        val existing = binOfAddress
        if (existing != null && binOfAddressIndex === index) return existing
        val binOf = IntArray(dataFrame.unfilteredDataFrame.rowCount) { -1 }
        val list = ArrayList<Bin>(index.size)
        for ((bin, addresses) in index) {
            val b = list.size
            list.add(bin)
            for (a in addresses) binOf[a] = b
        }
        binOfAddress = binOf
        binList = list
        binOfAddressIndex = index
        return binOf
    }

    /**
     * The rows the other filters now leave out ([filtered]) and now keep ([unfiltered]) counted in their bins: their
     * bins read from the index ([binOfAddress]), the changes of the counts added up per bin before they are made.
     */
    private fun count(filtered: IntArray?, unfiltered: IntArray?) {
        if (filtered != null || unfiltered != null) countInBins(filtered, unfiltered)
        updateActive()
    }

    private fun countInBins(filtered: IntArray?, unfiltered: IntArray?) {
        val binOf = binOfAddress()
        val bins = binList
        val change = IntArray(bins.size)
        if (filtered != null) for (a in filtered) { val b = binOf[a]; if (b >= 0) change[b]++ }
        if (unfiltered != null) for (a in unfiltered) { val b = binOf[a]; if (b >= 0) change[b]-- }
        val counts = filterCounts!!
        for (b in change.indices) {
            if (change[b] != 0) {
                val bin = bins[b]
                val count = counts.get(bin) + change[b]
                if (count > 0) counts.put(bin, count) else counts.remove(bin)
            }
        }
        val groups = groups
        if (groups != null && groups.isNotEmpty()) {
            if (filtered != null) removeFromGroups(groups.values, filtered)
            if (unfiltered != null) for (a in unfiltered) {
                val b = binOf[a]
                if (b >= 0) { val row = dataFrame.unfilteredDataFrame.getRowKey(a); for (group in groups.values) group.add(bins[b], row) }
            }
        }
    }

    private fun removeFromGroups(groups: Collection<Group<Row, Bin>>, filtered: IntArray) {
        val binOf = binOfAddress()
        for (a in filtered) {
            val b = binOf[a]
            if (b >= 0) { val row = dataFrame.unfilteredDataFrame.getRowKey(a); for (group in groups) group.remove(binList[b], row) }
        }
    }

    override fun getGroup(reducer: Reducer<Row, Bin>): Group<Row, Bin> {
        dataFrame.noticeRows()
        if (groups == null) {
            groups = HashMap<Reducer<Row, Bin>, Group<Row, Bin>>()
        } else {
            if (groups!!.containsKey(reducer)) {
                return groups!!.get(reducer)!!
            }
        }
        // Not reduced since a change of the values, the counts may be of filters since changed: both made from those of now
        if (!reducedSinceChange) countsDirty = true
        settleCounts()
        val group = DefaultGroup<Row, Bin>(bins!!.size(), reducer, dataFrame.unfilteredDataFrame, strategy)
        // Without the rows that the counts leave out now: those of the last reduce, or of the changes followed since
        val others = if (otherActiveStale || !reducedSinceChange) dataFrame.otherActiveIndicesNow(this) else otherActiveIndices
        dataFrame.computeFiltered(null, others)?.let { removeFromGroups(listOf(group), it) }
        group.settle = { settleCounts() }
        groups!!.put(reducer, group)
        return group
    }

    override fun materializeIndex() {
        var index: MutableMap<Bin, MutableList<Int>> = HashMap<Bin, MutableList<Int>>()

        // ToDo: Series is probably unneeded, can obtain the row direction from dataFrame.unfilteredDataFrame
        val binningStrategy = strategy
        // Those selected are counted when they are read, from the selection
        countedSelected = null
        if (binningStrategy != null) {
            val size: Int = dataFrame.unfilteredDataFrame.rowCount
            for (address in 0 until size) {
                val row: Row = dataFrame.unfilteredDataFrame.getRowKey(address)
                if (binningStrategy.isBinnable(row)) {
                    val bin = binningStrategy.rowToBin(row)
                    val indices: MutableList<Int>?
                    if (index.containsKey(bin)) {
                        indices = index[bin]
                    } else {
                        indices = ArrayList<Int>()
                        index[bin] = indices
                    }
                    indices!!.add(address)
                }
            }
        }
        val arrayIndex = createMap(index)
        var maxValueCount = 0
        var sumValueCount = 0
        if (binningStrategy != null) {
            for ((key, value) in index) {
                val indices: IntArray = value.toIntArray()
                arrayIndex[key] = indices
                if (indices.size > maxValueCount) {
                    maxValueCount = indices.size
                }
                sumValueCount += indices.size
            }
        }
        this.maxValueCount = maxValueCount
        this.sumValueCount = sumValueCount
        var bins: List<Bin> = ArrayList<Bin>(arrayIndex.keys)
        //        Collections.sort(bins, new UniversalComparator());
        this.index = arrayIndex
        this.bins = bins.asRandomAccessIterable()
        activeIndices = updateActiveIndices()
        // Else with the counts, when they are read
        if (!countsDirty) updateActive()
    }

    /** A map that the index is made in, large enough for the bins of [map]; it is empty. */
    protected fun createMap(map: Map<Bin, MutableList<Int>>): MutableMap<Bin, IntArray> {
        return HashMap<Bin, IntArray>(map.size)
    }

    override fun toString(): String {
        return "Dimension{" +
                "column=" + column +
                '}'
    }
}