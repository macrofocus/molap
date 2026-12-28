/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.mapInParallel
import org.molap.platform.copyOnWriteList
import org.molap.filter.Filter
import org.molap.filter.MutableIndexFilter
import org.molap.filter.SimpleFilter
import org.molap.filter.SimpleIndexFilter
import org.molap.selection.MutableSelection
import org.molap.dataframe.DataFrame
import org.molap.dataframe.ReMappedDataFrame
import org.molap.dataframe.ReMappedRecipe
import org.molap.index.DefaultUniqueIndex
import org.molap.index.DefaultUniqueIndex.Companion.fromArray
import org.molap.index.UniqueIndex
import kotlin.jvm.JvmField
import kotlin.jvm.JvmOverloads

/**
 * The rows of a data frame that all its filters keep. The filters are the [Dimension]s made from its columns: by category
 * ([getCategoricalDimension]), by range ([getOrdinalDimension]), by text ([getSearchDimension])… A change in one of them
 * updates the rows, the counts of the other dimensions and, if there is one, the output filter, which has what is left out.
 *
 * ToDo: Could use less memory by compressing all the pointers (int array), especially since direct traversal is not needed and accessing the pointers is unfrequent. Could be stored in a Gzipped byte array or ByteBuffer, or using some of the compression techniques of https://github.com/lemire/JavaFastPFOR
 *
 * ToDo: Also possible would to obtain how many unique values exist in each column to select appropriate data structure, as well as knowing whether the values could be accessed with less memory consuming (byte, short) pointers.
 *
 * @param Row the type of row keys
 * @param Column the type of column keys
 * @param Value the type of values
 * @author Luc Girardin
 */
class SubsetDataFrame<Row, Column, Value>(dataFrame: DataFrame<Row, Column, Value>, outputFilter: MutableIndexFilter<Row>?, selection: MutableSelection<Row>?) :
    ReMappedDataFrame<Row, Column, Value>(dataFrame, DefaultReMappedRecipe<Row, Column, Value>(dataFrame)) {
    private var timer: UpdateTimer? = null
    private var executor: UpdateExecutor? = null
    private val outputFilter: MutableIndexFilter<Row>?
    private val selection: MutableSelection<Row>?
    private var activeIndices: IntArray? = null

    /** The [activeIndices] last given to the output filter: its next event tells the rows that changed since. */
    private var publishedIndices: IntArray? = null
    private val categoricalDimensions: MutableMap<Column, CategoricalDimension<Row, Column, Value>> = mutableMapOf()
    private val ordinalDimensions: MutableMap<Column, OrdinalDimension<Row, Column, Value>> = mutableMapOf()
    private val itemsDimension: DefaultItemsDimension<Row, Column, Value>
    private val dimensions: MutableList<Dimension<Row>> = copyOnWriteList<Dimension<Row>>()
    private val filteringCallback: AbstractDimension.FilteringCallback<Row> = ReducingFilteringCallback<Any?>()

    /**
     * Per row of the unfiltered data frame, the number of the dimensions whose filter leaves it out: null until the
     * first change of a filter followed by its changes ([applyChange]), then kept up to date by them. A row is in the
     * subset when its count is 0, and kept by the filters of the other dimensions than d when it is 0, or 1 and d's
     * filter leaves it out. crossfilter.js keeps a bit per dimension instead; a count sets no limit on their number.
     */
    private var counts: ShortArray? = null

    /** What the filters of the dimensions keep, a clause per dimension that filters. */
    val clauses: List<Clause>
        get() = dimensions.mapNotNull { it.clause }

    /**
     * The filters as one expression of [org.molap.expression.ExpressionParser]'s language, the clauses joined by AND
     * (TRUE when none filters); null if one of them cannot be said in it (rows chosen one by one, dates).
     */
    val expression: String?
        get() {
            val clauses = clauses
            if (clauses.isEmpty()) return "TRUE"
            val expressions = clauses.map { it.expression ?: return null }
            return if (expressions.size == 1) expressions[0] else expressions.joinToString(" AND ") { "($it)" }
        }

    /** How many changes of the filters were followed by their rows (for the tests). */
    internal var changesFollowed = 0
        private set

    /** Whether the changes of the filters are followed one by one: neither a timer nor an executor defers them. */
    private val followsChanges: Boolean
        get() = timer == null && executor == null

    @JvmOverloads
    constructor(dataFrame: DataFrame<Row, Column, Value>, outputFilter: MutableIndexFilter<Row>? = SimpleIndexFilter<Row>()) : this(
        dataFrame,
        outputFilter,
        null
    ) {
    }

    /** The data frame with all its rows. */
    val unfilteredDataFrame: DataFrame<Row, Column, Value>
        get() = originalDataFrame

    /** The filter that has the rows that the dimensions leave out, if there is one. */
    fun getOutputFilter(): Filter<Row>? {
        return outputFilter
    }

    /** A new dimension of the [column], whose rows are put in bins by the [binningStrategy]. */
    fun <Bin> getBinningDimension(
        column: Column,
        binningStrategy: SingleBinningDimension.SingleBinningStrategy<Row, Bin>?
    ): SingleBinningDimension<Row, Bin> {
        val dimension: SingleBinningDimension<Row, Bin> =
            DefaultBinningDimension<Row, Column, Value, Bin>(this, column, filteringCallback, selection, binningStrategy)
        addReduced(dimension)
        return dimension
    }

    /** Follows a new [dimension], unless its rows cannot be counted (its column never was). */
    private fun addReduced(dimension: Dimension<Row>) {
        dimensions.add(dimension)
        try {
            reduceDimension(dimension)
        } catch (e: Throwable) {
            dimensions.remove(dimension)
            (dimension as? DefaultBinningDimension<Row, *, *, *>)?.isFollowed = false
            throw e
        }
    }

//    fun <Bin> getBinningDimension(
//        binningStrategy: MultiBinningDimension.MultiBinningStrategy<Row, Bin>?,
//        vararg columns: Column
//    ): MultiBinningDimension<Row, Bin> {
//        val dimension: MultiBinningDimension<Row, Bin> =
//            DefaultMultiBinningDimension<Row, Column, Value, Bin>(this, filteringCallback, selection, binningStrategy, true, *columns)
//        dimensions.add(dimension)
//        reduceDimension(dimension)
//        return dimension
//    }

    /** The dimension whose bins are the values of the [column], the same one each time. */
    fun getCategoricalDimension(column: Column): CategoricalDimension<Row, Column, Value> {
        return if (categoricalDimensions.containsKey(column)) {
            categoricalDimensions[column]!!
        } else {
            val dimension: CategoricalDimension<Row, Column, Value> =
                DefaultCategoricalDimension<Row, Column, Value>(this, column, filteringCallback, selection)
            addReduced(dimension)
            categoricalDimensions[column] = dimension
            dimension
        }
    }

    /** The dimension that [getCategoricalDimension] gives for the [column], null as long as none was asked for: none is made. */
    fun categoricalDimensionOrNull(column: Column): CategoricalDimension<Row, Column, Value>? = categoricalDimensions[column]

    /** The dimension that [getOrdinalDimension] gives for the [column], null as long as none was asked for: none is made. */
    fun ordinalDimensionOrNull(column: Column): OrdinalDimension<Row, Column, Value>? = ordinalDimensions[column]

    /** A new dimension of the [column], whose bins are the intervals that the [distributionStrategy] gives. */
    fun <Bin> getDistributionDimension(
        column: Column,
        distributionStrategy: DistributionDimension.DistributionStrategy<Value, Bin>
    ): DistributionDimension<Row, Value, Bin> {
//        final UnivariateStatistics statistics = getStatistics(column);
//        new FixedBinningStrategy<Value>(10, statistics.getMinimum().doubleValue(), statistics.getMaximum().doubleValue();
        val dimension: DistributionDimension<Row, Value, Bin> =
            DefaultDistributionDimension<Row, Column, Value, Bin>(this, column, filteringCallback, selection, distributionStrategy)
        // Its counts those of the rows the others keep now (not until their next change)
        addReduced(dimension)
        return dimension
    }

    /** The dimension that filters the [column] by a range, the same one each time. */
    fun getOrdinalDimension(column: Column): OrdinalDimension<Row, Column, Value> {
        return if (ordinalDimensions.containsKey(column)) {
            ordinalDimensions[column]!!
        } else {
            val dimension: OrdinalDimension<Row, Column, Value> =
                DefaultOrdinalDimension<Row, Column, Value>(this, column, filteringCallback)
            dimensions.add(dimension)
            ordinalDimensions[column] = dimension
            reduceDimension(dimension)
            dimension
        }
    }

    /**
     * Leaves [rows] out of the subset on behalf of [source] (the selection of a visual, a search): a row comes back
     * once no source leaves it out any more, so sources do not undo each other's filtering.
     */
    fun filterRows(rows: Iterable<Row>, source: Any): Unit = noticingErrors {
        itemsDimension.filter.setFilteredIterable(rows, true, source)
    }

    /**
     * Leaves out exactly [rows] on behalf of [source]: the rows it left out before and that are not in [rows] come
     * back (as long as no other source leaves them out), those that are no longer in the data once they are again.
     */
    fun setFilteredRows(rows: Iterable<Row>, source: Any): Unit = noticingErrors {
        val filtered = rows.toSet()
        val filter = itemsDimension.filter
        // Another filter does not tell the rows that it leaves out: those of the data then
        val leftOut = if (filter is SimpleFilter) filter.iterator().asSequence().filter { filter.isFilteredBy(it, source) }.asIterable() else unfilteredDataFrame.rows()
        filter.setFilteredState(filtered, leftOut.filter { it !in filtered }, source)
    }

    /** Brings back every row that [source] left out with [filterRows] or [setFilteredRows]. */
    fun clearFilteredRows(source: Any): Unit = noticingErrors {
        itemsDimension.filter.clearFilterBy(source)
    }

    private var searchDimension: SearchDimension<Row>? = null

    /**
     * The search box of the subset: the rows a text matches in a
     * [org.molap.search.TextIndex], kept with those of the other dimensions (whose counts follow it). One per subset,
     * made at the first call.
     */
    fun getSearchDimension(): SearchDimension<Row> = searchDimension ?: DefaultSearchDimension(this, filteringCallback).also {
        searchDimension = it
        dimensions.add(it)
    }

    /**
     * The dimension of the rows that [source] keeps by a question of its own (a brush over two columns, for example), the same
     * one each time for the same source, until it is removed ([removeDimension]). Sources do not undo each other's filtering.
     */
    fun getRowsDimension(source: Any): RowsDimension<Row, Column, Value> = rowsDimensionOrNull(source)
        ?: DefaultRowsDimension(this, source, filteringCallback).also { dimensions.add(it) }

    /** The dimension that [getRowsDimension] gives for the [source], null as long as none was asked for: none is made. */
    fun rowsDimensionOrNull(source: Any): RowsDimension<Row, Column, Value>? {
        for (dimension in dimensions) {
            @Suppress("UNCHECKED_CAST")
            if (dimension is DefaultRowsDimension<Row, *, *> && dimension.source == source) return dimension as RowsDimension<Row, Column, Value>
        }
        return null
    }

    /**
     * The addresses of the rows that all the filters but that of [dimension] keep, sorted; null if they keep every row. What a
     * plot that filters shows for its own filter to stay adjustable: the rows it leaves out itself are among them.
     */
    fun activeIndicesWithout(dimension: Dimension<Row>): IntArray? = noticingErrors {
        noticeRows()
        otherActiveIndicesNow(dimension)
    }

//    fun createTextDimension(vararg columns: Column): DefaultTextDimension<Row, Column, Value> {
//        val dimension: DefaultTextDimension<Row, Column, Value> =
//            DefaultTextDimension<Row, Column, Value>(this, filteringCallback, selection, *columns)
//        addDimension(dimension)
//        return dimension
//    }

    /**
     * Follows a [dimension] again after [removeDimension] (nothing when it is followed already): its filter is in force
     * again, over the rows and the values of now, and it counts those that the other filters keep now. As a new one, it is
     * not followed when its rows cannot be found. What the filter of another dimension or a listener throws comes once it
     * is followed.
     */
    fun addDimension(dimension: Dimension<Row>): Unit = noticingErrors {
        if (dimensions.any { it === dimension }) return
        noticeRows()
        // The others count the changes that they followed while the filters are still those of the counts
        stopFollowingChanges()
        val binning = dimension as? DefaultBinningDimension<Row, *, *, *>
        try {
            if (binning != null && !binning.isFollowed) binning.isFollowed = true else dimension.rowsChanged()
            // The filter chosen by now and its rows, of which the subset is not told yet
            (dimension as? AbstractDimension<Row>)?.refresh()
            binning?.bins
        } catch (e: Throwable) {
            binning?.isFollowed = false
            throw e
        }
        // A listener told of its filter may have changed another one: its counts are not followed without this dimension
        stopFollowingChanges()
        dimensions.add(dimension)
        if (searchDimension == null && dimension is SearchDimension<Row>) searchDimension = dimension
        if (dimension.hasFilter) reduceDimensions(null) else reduceDimension(dimension)
    }

    /** The [dimension] is no longer followed, until [addDimension]: the rows that only its filter left out come back. */
    fun removeDimension(dimension: Dimension<Row>): Unit = noticingErrors {
        if (categoricalDimensions.containsValue(dimension)) {
            throw UnsupportedOperationException()
        }
        if (ordinalDimensions.containsValue(dimension)) {
            throw UnsupportedOperationException()
        }
        noticeRows()
        // The others count the changes that they followed while the filters are still those of the counts
        stopFollowingChanges()
        if (dimension === searchDimension) searchDimension = null
        // No longer told of the rows nor of the selection, it neither counts at a step of the executor nor filters when its
        // timer fires: a change that waits is made when it is added again
        waiting.remove(dimension)
        (dimension as? AbstractDimension<Row>)?.updateWaits = false
        dimension.updateTimer = null
        (dimension as? DefaultBinningDimension<Row, *, *, *>)?.isFollowed = false
        if (dimensions.remove(dimension) && dimension.hasFilter) reduceDimensions(dimension)
    }

    /**
     * Filter using MutableList<Int>
     */
    fun updateFilters(): Unit = noticingErrors {
        updateWaits = false
        noticeRows()
        updateActiveIndices()
        publish(null, null)
    }

    private fun computeRowIndex(): UniqueIndex<Row> {
        return if (categoricalDimensions.size > 0) {
            var intersection: IntArray? = null
            var noActiveIndices = true
            for (dimension in categoricalDimensions.values) {
                val activeIndices: IntArray? = dimension.activeIndices
                if (activeIndices != null) {
                    noActiveIndices = false
                    intersection = if (intersection == null) {
                        activeIndices
                    } else {
                        SortedArraySetOperations.intersectSortedArrays(intersection, activeIndices)
                    }
                }
            }
            val indices = intersection
            if (noActiveIndices) {
                originalDataFrame.rowIndex
            } else {
                if (indices != null) {
                    @Suppress("UNCHECKED_CAST")
                    val rows = arrayOfNulls<Any>(indices.size) as Array<Row>
                    for (i in indices.indices) {
                        val index = indices[i]
                        rows[i] = originalDataFrame.getRowKey(index)
                    }
                    fromArray(rows)
                } else {
                    DefaultUniqueIndex<Row>()
                }
            }
        } else {
            originalDataFrame.rowIndex
        }
    }

    /**
     * Filter using raw arrays
     */
    fun updateFiltersUsingArrays() {
        setRecipe(object : ReMappedRecipe<Row, Column> {
            override fun buildRowIndex(): UniqueIndex<Row> {
                return if (categoricalDimensions.size > 0 || ordinalDimensions.size > 0) {
                    val intersection = intersectActiveIndices(null)
                    if (intersection != null) {
                        @Suppress("UNCHECKED_CAST")
                        val rows = arrayOfNulls<Any>(intersection.size) as Array<Row>
                        for (i in intersection.indices) {
                            val index = intersection[i]
                            rows[i] = originalDataFrame.getRowKey(index)
                        }
                        fromArray(rows)
                    } else {
                        DefaultUniqueIndex<Row>()
                    }
                } else {
                    originalDataFrame.rowIndex
                }
            }

            override fun buildColumnIndex(): UniqueIndex<Column> {
                return originalDataFrame.columnIndex
            }
        })
    }

    /** Finds the rows that all the dimensions keep, and returns their addresses, sorted; null if they keep them all. */
    fun updateActiveIndices(): IntArray? {
        val intersection = intersectActiveIndices(null)
        activeIndices = intersection
        return intersection
    }

    private fun intersectActiveIndices(skip: Dimension<*>?): IntArray? {
        var intersection: IntArray? = null
        for (dimension in dimensions) {
            if (dimension !== skip) {
                val activeIndices: IntArray? = dimension.activeIndices
                if (activeIndices != null) {
                    intersection = if (intersection == null) {
                        activeIndices
                    } else {
                        SortedArraySetOperations.intersectSortedArrays(intersection, activeIndices)
                    }
                }
            }
        }
        return intersection
    }

    private fun intersectActiveIndicesOld(skip: Dimension<*>): IntArray? {
        var intersection: IntArray? = null
        for (dimension in categoricalDimensions.values) {
            if (dimension !== skip) {
                val activeIndices: IntArray? = dimension.activeIndicesUsingArrays
                if (activeIndices != null) {
                    intersection = if (intersection == null) {
                        activeIndices
                    } else {
                        SortedArraySetOperations.intersectSortedArrays(intersection, activeIndices)
                    }
                }
            }
        }
        return intersection
    }

    /**
     * Makes the categorical dimensions of the [columns]; the rows of their bins are found when they are first needed.
     */
    fun defineIndex(vararg columns: Column) {
        for (column in columns) {
            getCategoricalDimension(column)
        }
    }

    /** Finds the rows of each value of the [columns] now, on several threads where the platform has them. */
    fun materializeIndex(vararg columns: Column) {
        val materialize: (Column) -> Unit = { column ->
            try {
                getCategoricalDimension(column).materializeIndex()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        if (MULTITHREADED) {
            columns.toList().mapInParallel(materialize)
        } else {
            for (column in columns) {
                materialize(column)
            }
        }
    }

    /**
     * New values of the same rows (live data): the filters on values are applied again; when they keep the same rows,
     * the change is passed on as new values (the views keep what depends on the rows), else as any change.
     */
    protected override fun originalDataFrameChanged(event: DataFrameEvent<Row, Column>): Unit = noticingErrors {
        if (event.isStructureChanged) {
            originalDataFrameChanged()
            return
        }
        // An edit by a listener told of other rows before the subset
        noticeRows()
        val before = activeIndices
        invalidateFilters(rowsChanged = false)
        val after = updateActiveIndices()
        if (!givesRows && if (before == null) after == null else after != null && before.contentEquals(after)) {
            if (publishedIndices === before) publishedIndices = after
            notifyDataFrameChanged(DataFrameEvent(null, event.affectedColumns, false, event.kind))
        } else {
            activeIndices = before
            scheduleUpdateFilters()
        }
    }

    protected override fun originalDataFrameChanged(): Unit = noticingErrors {
        invalidateFilters(rowsChanged = true)
        // Their columns are looked for now, as one may be there only until the counts are made again (by the timer), and once
        // all of them know of the change, as an error may come from reading one
        for (dimension in dimensions) (dimension as? DefaultBinningDimension<Row, *, *, *>)?.isColumnGone
        scheduleUpdateFilters()
    }

    private val timerListener: UpdateTimerListener = object : UpdateTimerListener {
        override fun timerTriggered() {
            updateFilters()
        }
    }

    /** Whether an update waits for the [timer]. */
    private var updateWaits = false

    /** An update that waits for the former timer waits for the new one, or is made at once when there is none. */
    fun setTimer(timer: UpdateTimer?) {
        if (timer === this.timer) return
        if (timer != null) stopFollowingChanges()
        this.timer?.removeTimerListener(timerListener)
        this.timer = timer
        timer?.addTimerListener(timerListener)
        if (updateWaits) scheduleUpdateFilters()
    }

    /**
     * Whether an error that the application caught stopped a change or a count halfway, that of a full stack, which may come
     * anywhere: all that is known of the rows is then forgotten at the next change or reading of the counts ([noticeRows]), and
     * the rows of the subset are given again with the next change. Set without a call, for which the stack may be too full
     * still.
     */
    @JvmField
    internal var isHalfway = false

    /** Whether the rows of the subset are still to be given ([publish]) since they were forgotten. */
    internal var givesRows = false
        private set

    /** What [change] gives, noticing the error that stops it. */
    internal inline fun <T> noticingErrors(change: () -> T): T = try {
        change()
    } catch (e: Throwable) {
        if (e !is Exception) isHalfway = true
        throw e
    }

    /** All that is known of the rows is forgotten, to be made again from the data and the filters chosen. */
    private fun forget(): Unit = noticingErrors {
        isHalfway = false
        givesRows = true
        untold.clear()
        rowsKnown = originalDataFrame.rowCount
        counts = null
        activeIndices = null
        for (dimension in dimensions) {
            (dimension as? AbstractDimension<Row>)?.takeFilter()
            dimension.rowsChanged()
        }
    }

    /** The number of rows of the unfiltered data frame that the dimensions were last told of. */
    private var rowsKnown = dataFrame.rowCount

    /**
     * The rows below may be others already, although the subset is still to be told (a listener told before it reads
     * the counts): the addresses that the dimensions keep are forgotten now.
     */
    internal fun noticeRows() {
        if (isHalfway) forget()
        if (originalDataFrame.rowCount != rowsKnown) noticingErrors { invalidateFilters(rowsChanged = true) }
    }

    /** Another number each time that the rows are others: what tells of their addresses is then out of date. */
    internal var rowsVersion = 0
        private set

    /** The values changed, or the rows too ([rowsChanged]: added, removed, their addresses others). */
    private fun invalidateFilters(rowsChanged: Boolean) {
        rowsKnown = originalDataFrame.rowCount
        if (rowsChanged) {
            rowsVersion++
            counts = null
            publishedIndices = null
        } else {
            stopFollowingChanges()
        }
        for (dimension in dimensions) {
            if (rowsChanged) dimension.rowsChanged() else dimension.markDirty()
        }
        activeIndices = null
    }

    /** Has the filters applied: after a delay if there is a timer, else at once. */
    protected fun scheduleUpdateFilters() {
        if (timer != null) {
            updateWaits = true
            timer!!.restart()
        } else {
            updateFilters()
        }
    }

    /**
     * The addresses of the rows that are in [oldIndices] and not in [newIndices], both sorted, null for every row; null
     * if there is none.
     */
    fun computeFiltered(oldIndices: IntArray?, newIndices: IntArray?): IntArray? {
        val filtered: IntArray?
        filtered = if (oldIndices == null) {
            if (newIndices == null) {
                null
            } else {
                // Everything was active
                SortedArraySetOperations.diffSortedTIntArrays(unfilteredDataFrame.rowCount, newIndices)
            }
        } else {
            if (newIndices == null) {
                // Everything is now active
                null
            } else {
                SortedArraySetOperations.diffSortedTIntList(oldIndices, newIndices)
            }
        }
        return filtered
    }

    /**
     * The addresses of the rows that are in [newIndices] and not in [oldIndices], both sorted, null for every row; null
     * if there is none.
     */
    fun computeUnfiltered(oldIndices: IntArray?, newIndices: IntArray?): IntArray? {
        val unfiltered: IntArray?
        unfiltered = if (oldIndices == null) {
            if (newIndices == null) {
                null
            } else {
                // Everything was active
                null
            }
        } else {
            if (newIndices == null) {
                // Everything is now active
                SortedArraySetOperations.diffSortedTIntArrays(unfilteredDataFrame.rowCount, oldIndices)
            } else {
                SortedArraySetOperations.diffSortedTIntList(newIndices, oldIndices)
            }
        }
        return unfiltered
    }

    /**
     * Follows the data frame and the selection no more, which would keep it otherwise (the dimensions listen to the selection):
     * for a subset that is not used any more, when these are.
     */
    fun dispose() {
        originalDataFrame.removeDataFrameListener(dataFrameListener)
        for (dimension in dimensions) (dimension as? DefaultBinningDimension<Row, *, *, *>)?.isFollowed = false
    }

    /** Stops filtering: every dimension keeps every row. */
    fun reset() {
        for (dimension in dimensions) {
            dimension.filterAll()
        }
    }

    /** Has the rows of the dimensions counted again in steps by the [executor], or at once if null. */
    fun setExecutor(executor: UpdateExecutor?): Unit = noticingErrors {
        noticeRows()
        if (executor != null) stopFollowingChanges()
        if (executor === this.executor) return
        this.executor = executor
        // What the steps of the former one were still to reduce
        cancelableReduceDimensions?.cancel()
        cancelableReduceDimensions = null
        val change = Change()
        for (dimension in waiting) change.attempt { countReduced(dimension, change) }
        waiting.clear()
        tellListeners(change) {}
    }

    private inner class ReducingFilteringCallback<Bin> : AbstractDimension.FilteringCallback<Row> {
        override fun filteringChanged(event: AbstractDimension.FilteringEvent<Row>) {
            // A dimension removed since filters no more
            if (dimensions.none { it === event.getDimension() }) return
            if (followsChanges && event.filteredIndices != null && event.unfilteredIndices != null) {
                applyChange(event)
            } else {
                stopFollowingChanges()
                reduceDimensions(event.getDimension())
            }
        }
    }

    /**
     * Follows the change of the filter of a dimension by the rows it changes (crossfilter.js's way): the [counts] of
     * the rows the filter now leaves out or keeps are changed, and from them each other dimension is given the rows
     * the other filters now leave out or keep ([Dimension.reduceDelta]), and the output filter those of the subset.
     * The work is that of the rows that change times the dimensions, but for the rows of the subset found again in
     * the counts (one pass over a short per row).
     */
    private fun applyChange(event: AbstractDimension.FilteringEvent<Row>) {
        changesFollowed++
        val changed = event.getDimension()
        val left = event.filteredIndices!!.get() ?: IntArray(0)
        val entered = event.unfilteredIndices!!.get() ?: IntArray(0)
        val n = unfilteredDataFrame.rowCount
        var counts = counts
        val followed = counts != null && counts.size == n
        if (counts == null || !followed) {
            // The filters as they are now, this change included
            counts = try {
                countFilters(n)
            } catch (e: Throwable) {
                missChange()
                throw e
            }
            this.counts = counts
        } else {
            for (r in left) counts[r]++
            for (r in entered) counts[r]--
        }
        val others = dimensions.filter { it !== changed }
        val filtering = others.filter { it.hasFilter }
        val subsetLeft = IntArrayBuilder()
        val subsetEntered = IntArrayBuilder()
        // The rows left out (or kept) by one other filter only: they change for that dimension alone
        val ownLeft = HashMap<Dimension<Row>, IntArrayBuilder>()
        val ownEntered = HashMap<Dimension<Row>, IntArrayBuilder>()
        for (r in left) {
            when (counts[r] - 1) {
                0 -> subsetLeft.add(r)
                1 -> filtering.firstOrNull { it.isFilteredAt(r) }?.takeIf { it.isReducable }?.let { ownLeft.getOrPut(it) { IntArrayBuilder() }.add(r) }
            }
        }
        for (r in entered) {
            when (counts[r].toInt()) {
                0 -> subsetEntered.add(r)
                1 -> filtering.firstOrNull { it.isFilteredAt(r) }?.takeIf { it.isReducable }?.let { ownEntered.getOrPut(it) { IntArrayBuilder() }.add(r) }
            }
        }
        val filtered = subsetLeft.toIntArray()
        val unfiltered = subsetEntered.toIntArray()
        val previous = activeIndices
        val rows = when {
            dimensions.none { it.hasFilter } -> null
            // The previous rows, those filtered out removed and those unfiltered added: a pass over the rows kept
            // (when they are those of the counts: not while a change that is not followed is told)
            previous != null && followed -> withChanges(previous, filtered, unfiltered)
            else -> zeros(counts)
        }
        activeIndices = rows
        // The rows of the subset known and the change counted by every dimension before any listener is told: it may read
        // the others, or make another change, which starts from them
        val change = Change()
        for (dimension in others) {
            if (!dimension.isReducable) continue
            val f = ownLeft[dimension]?.let { SortedArraySetOperations.unionSortedArrays(filtered, it.toIntArray()) } ?: filtered
            val u = ownEntered[dimension]?.let { SortedArraySetOperations.unionSortedArrays(unfiltered, it.toIntArray()) } ?: unfiltered
            if (dimension is DefaultBinningDimension<Row, *, *, *>) {
                // Not by the rows of this change alone when one before may have stopped halfway (a strategy that failed)
                val told = if (followed) dimension.countDelta(f, u) else dimension.countReduced(otherActiveIndicesNow(dimension))
                if (told != null) untold.add(change to told)
            } else {
                untold.add(change to { dimension.reduceDelta(f, u) })
            }
        }
        tellListeners(change) {
            // Those of this change are the rows to tell unless a listener made another one, whose event told them already
            val alone = followed && publishedIndices === previous && activeIndices === rows
            if (alone) publish(filtered, unfiltered) else publish(null, null)
        }
    }

    /** A change whose listeners are told, with the first exception it met: of a strategy, a reducer, a listener, the output filter. */
    private class Change {
        private var failure: Exception? = null

        fun attempt(tell: () -> Unit) {
            try {
                tell()
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
        }

        fun throwFailure() {
            failure?.let { throw it }
        }
    }

    /**
     * What the listeners of the dimensions are still to be told, in the order of the changes: one of them may make another
     * change, whose own are told after those left of the change that it was told of.
     */
    private val untold = ArrayDeque<Pair<Change, () -> Unit>>()

    /**
     * Tells the listeners, then does [then]: all of it even when one of them fails, or a reducer. The first exception that
     * the [change] met is thrown at the end; one of a change before, whose listeners were left to tell, is thrown to who
     * made that one. An error is thrown at once and nothing more is told: listeners that change each other's filter for
     * ever fill the stack, and each of those left would fill it again, at every level.
     */
    private fun tellListeners(change: Change, then: () -> Unit) {
        try {
            while (untold.isNotEmpty()) {
                val (of, tell) = untold.removeFirst()
                of.attempt(tell)
            }
            change.attempt(then)
        } catch (e: Throwable) {
            // Not told with the next change
            untold.clear()
            throw e
        }
        change.throwFailure()
    }

    /** The count of each row of the filters that leave it out, from the active indices of the dimensions. */
    private fun countFilters(n: Int): ShortArray {
        val counts = ShortArray(n)
        for (dimension in dimensions) {
            if (!dimension.hasFilter) continue
            val active = dimension.activeIndices ?: continue
            var k = 0
            for (r in 0 until n) {
                if (k < active.size && active[k] == r) k++ else counts[r]++
            }
        }
        return counts
    }

    /**
     * Gives the rows of the subset ([activeIndices] now, the changes that a listener made meanwhile included), those
     * [filtered] out and [unfiltered] since the last time: null when they are not known, found if a listener asks for them.
     */
    private fun publish(filtered: IntArray?, unfiltered: IntArray?) {
        if (isHalfway) forget()
        if (givesRows) {
            updateActiveIndices()
            givesRows = false
            return publish(null, null)
        }
        val newIndices = activeIndices
        val rowIndex: UniqueIndex<Row> = if (newIndices != null) originalDataFrame.rowIndex.keepAddresses(newIndices) else originalDataFrame.rowIndex
        val publication = ++publications
        // A listener of the output filter that fails, then one of the data frame: the first exception is the one thrown
        val giving = Change()
        try {
            if (outputFilter != null && outputFilter.isEnabled) {
                val oldIndices = publishedIndices
                publishedIndices = newIndices
                giving.attempt {
                    outputFilter.setIndex(
                        rowIndex,
                        if (filtered != null) AbstractDimension.IndicesIterable<Row>(unfilteredDataFrame, filtered)
                        else AbstractDimension.IndicesIterable<Row>(unfilteredDataFrame, FilteredIndicesSupplier(oldIndices, newIndices)),
                        if (unfiltered != null) AbstractDimension.IndicesIterable<Row>(unfilteredDataFrame, unfiltered)
                        else AbstractDimension.IndicesIterable<Row>(unfilteredDataFrame, UnfilteredIndicesSupplier(oldIndices, newIndices)),
                        if (newIndices == null) 0 else unfilteredDataFrame.rowCount - newIndices.size
                    )
                }
            }
        } finally {
            // Unless a listener of the output filter made another change, which has already given its rows
            if (publications == publication) giving.attempt { setRecipe(RowsReMappedRecipe(rowIndex)) }
        }
        giving.throwFailure()
    }

    /** How many times the rows were given ([publish]). */
    private var publications = 0

    /**
     * The sorted [rows] without the sorted [removed] (all among them) and with the sorted [added] (none among them). The next
     * ones are kept in variables, not read again for each row: there are up to millions, at each move of a range.
     */
    private fun withChanges(rows: IntArray, removed: IntArray, added: IntArray): IntArray {
        if (removed.isEmpty() && added.isEmpty()) return rows
        val result = IntArray(rows.size - removed.size + added.size)
        var i = 0
        var r = 0
        var a = 0
        var n = 0
        var nextRemoved = if (removed.isEmpty()) Int.MAX_VALUE else removed[0]
        var nextAdded = if (added.isEmpty()) Int.MAX_VALUE else added[0]
        while (i < rows.size) {
            val row = rows[i++]
            while (nextAdded < row) {
                result[n++] = nextAdded
                nextAdded = if (++a < added.size) added[a] else Int.MAX_VALUE
            }
            if (row == nextRemoved) {
                nextRemoved = if (++r < removed.size) removed[r] else Int.MAX_VALUE
            } else {
                result[n++] = row
            }
        }
        added.copyInto(result, n, a)
        return result
    }

    /** The indices of the zeros of [counts], in order: two passes without a branch on the values (counting, filling). */
    private fun zeros(counts: ShortArray): IntArray {
        var count = 0
        for (c in counts) count += if (c.toInt() == 0) 1 else 0
        val indices = IntArray(count + 1)
        var n = 0
        for (i in counts.indices) {
            indices[n] = i
            n += if (counts[i].toInt() == 0) 1 else 0
        }
        return indices.copyOf(count)
    }

    /**
     * The rows kept by the filters of the other dimensions than [dimension], now: from the [counts] when the changes
     * are followed by them, else from the active indices of the others. Null if they keep every row.
     */
    internal fun otherActiveIndicesNow(dimension: Dimension<Row>): IntArray? {
        val counts = counts ?: return intersectActiveIndices(dimension)
        if (dimensions.none { it !== dimension && it.hasFilter }) return null
        val result = IntArrayBuilder()
        for (r in counts.indices) {
            val c = counts[r].toInt()
            if (c == 0 || (c == 1 && dimension.isFilteredAt(r))) result.add(r)
        }
        return result.toIntArray()
    }

    /** The changes of the filters no longer followed by their rows: what they kept is made up to date first. */
    internal fun stopFollowingChanges() {
        if (counts != null) {
            for (dimension in dimensions) (dimension as? AbstractBinningDimension<Row, *, *, *>)?.settleOtherActiveIndices()
        }
        counts = null
    }

    /** A change of the filters that no dimension counts, as the rows of one of them are not found (its strategy fails). */
    internal fun missChange() {
        stopFollowingChanges()
        for (dimension in dimensions) (dimension as? DefaultBinningDimension<Row, *, *, *>)?.missChange()
    }

    /** The rows kept by the filters of the others than [dimension], which misses the change when they are not found. */
    private fun othersActiveFor(dimension: Dimension<Row>): IntArray? = try {
        intersectActiveIndices(dimension)
    } catch (e: Throwable) {
        (dimension as? DefaultBinningDimension<Row, *, *, *>)?.missChange()
        throw e
    }

    /** The dimensions that the steps of the [executor] are still to reduce, for the changes since they were last. */
    private val waiting = LinkedHashSet<Dimension<Row>>()

    private fun reduceNextWaiting() {
        val dimension = waiting.firstOrNull() ?: return
        waiting.remove(dimension)
        reduceDimension(dimension)
    }

    private var cancelableReduceDimensions: UpdateExecutor.Cancelable? = null
    private fun reduceDimensions(dimensionToSkip: Dimension<Row>?) {
        val executor = executor
        if (executor == null) {
            // As in applyChange, every dimension counts the change before any listener is told
            val change = Change()
            for (dimension in dimensions) {
                if (dimension.isReducable && dimension !== dimensionToSkip) change.attempt { countReduced(dimension, change) }
            }
            tellListeners(change) { scheduleUpdateFilters() }
            return
        }
        // Those that still wait since a change before stay among them, the dimension that changes now too
        for (dimension in dimensions) {
            if (dimension.isReducable && dimension !== dimensionToSkip) waiting.add(dimension)
        }
        if (waiting.isNotEmpty()) {
            val command = UpdateExecutor.Command {
                try {
                    reduceNextWaiting()
                } catch (e: Throwable) {
                    // The executor may make no more step: those left count the changes when they are next read, at the latest
                    for (dimension in waiting) (dimension as? DefaultBinningDimension<Row, *, *, *>)?.missChange()
                    throw e
                }
                waiting.isNotEmpty()
            }
            if (cancelableReduceDimensions != null) {
                cancelableReduceDimensions!!.cancel()
            }
            cancelableReduceDimensions = executor.scheduleIncremental(command)
        }
        scheduleUpdateFilters()
    }

    /** What [reduceDimension] does, but the listeners are told by [tellListeners], of [change]. */
    private fun countReduced(dimension: Dimension<Row>, change: Change) {
        val otherActiveIndices = othersActiveFor(dimension)
        if (dimension is DefaultBinningDimension<Row, *, *, *>) {
            dimension.countReduced(otherActiveIndices)?.let { untold.add(change to it) }
        } else {
            untold.add(change to { dimension.reduce(otherActiveIndices) })
        }
    }

    /** Counts the rows of the [dimension] again among those that the filters of the others keep, at once. */
    fun reduceDimension(dimension: Dimension<Row>): Unit = noticingErrors {
        noticeRows()
        val otherActiveIndices = othersActiveFor(dimension)

//                    System.err.println(event.getDimension() + "->" + dimension + ", filtered=" + event.getFiltered() + ", unfiltered" + event.getUnfiltered() + ", " + ", otherActiveIndices=" + Arrays.toString(otherActiveIndices));
        dimension.reduce(otherActiveIndices)
    }

    private inner class FilteredIndicesSupplier(private val oldIndices: IntArray?, private val newIndices: IntArray?) :
        AbstractDimension.IndicesSupplier {
        override fun get(): IntArray? {
            return computeFiltered(oldIndices, newIndices)
        }
    }

    private inner class UnfilteredIndicesSupplier(private val oldIndices: IntArray?, private val newIndices: IntArray?) :
        AbstractDimension.IndicesSupplier {
        override fun get(): IntArray? {
            return computeUnfiltered(oldIndices, newIndices)
        }
    }

    private inner class RowsReMappedRecipe(rowIndex: UniqueIndex<Row>) : ReMappedRecipe<Row, Column> {
        private val rowIndex: UniqueIndex<Row>
        override fun buildRowIndex(): UniqueIndex<Row> {
            return rowIndex
        }

        override fun buildColumnIndex(): UniqueIndex<Column> {
            return originalDataFrame.columnIndex
        }

        init {
            this.rowIndex = rowIndex
        }
    }

    companion object {
        private const val MULTITHREADED = false
    }

    init {
        itemsDimension = DefaultItemsDimension<Row, Column, Value>(
            this,
            if (outputFilter != null) outputFilter.inputFilter!! else SimpleFilter<Row>(),
            filteringCallback
        )
        dimensions.add(itemsDimension)
        this.outputFilter = outputFilter
        this.selection = selection
    }
}