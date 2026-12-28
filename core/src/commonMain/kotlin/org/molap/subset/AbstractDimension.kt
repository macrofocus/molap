/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.platform.Monitor
import org.molap.platform.WeakReference
import org.molap.platform.copyOnWriteList
import org.molap.platform.tellAll
import org.molap.dataframe.DataFrame

/**
 * The base of the dimensions: their listeners, and the filter that is updated at once or by the [updateTimer].
 *
 * @author Luc Girardin
 */
abstract class AbstractDimension<Row> : Dimension<Row> {
    /** Held while the filter is applied or the rows are counted, listeners included: one thread at a time. */
    internal val monitor = Monitor()

    /** A change of the filter that waits for the former timer waits for the new one, or is made at once when there is none. */
    override var updateTimer: UpdateTimer? = null
    set(value) {
        if (field === value) return
        field?.removeTimerListener(updateTimerListener)
        field = value
        field?.addTimerListener(updateTimerListener)
        if (updateWaits) scheduleUpdateFilter()
    }

    /** Whether a change of the filter waits for the [updateTimer]: until the next [updateFilter], whoever makes it. */
    internal var updateWaits = false
    private val listeners: MutableList<DimensionListener<Row>>
    private val updateTimerListener: UpdateTimerListener = object : UpdateTimerListener {
        override fun timerTriggered() {
            updateFilter()
        }
    }

    /** Has the filter updated: after a delay if there is an [updateTimer], else at once. */
    protected open fun scheduleUpdateFilter() {
        if (updateTimer != null) {
            updateWaits = true
            updateTimer!!.restart()
        } else {
            updateFilter()
        }
    }

    /** Applies the filter, and tells of the rows that it now leaves out or keeps. */
    protected abstract fun updateFilter()

    /** Puts the filter chosen in force, one that waits for the [updateTimer] too, without its rows: they are still to be found. */
    internal open fun takeFilter() {}

    /** Filters again now (not at the next tick of the [updateTimer]): the values changed, rows may enter or leave the range. */
    open fun refresh() = updateFilter()

    override fun addDimensionListener(listener: DimensionListener<Row>) {
        listeners.add(listener)
    }

    override fun addWeakDimensionListener(listener: DimensionListener<Row>) {
        val weakListener: WeakDimensionListener = WeakDimensionListener(listener)
        listeners.add(weakListener)
    }

    override fun removeDimensionListener(listener: DimensionListener<Row>) {
        if (listener is WeakDimensionListener) {
            val removed = listeners.remove(listener)
//                assert(removed) { listener }
        } else {
            var toRemove: DimensionListener<Row>? = null
            for (dimensionListener in listeners) {
                var comparable: DimensionListener<*>?
                comparable = if (dimensionListener is WeakDimensionListener) {
                    dimensionListener.reference
                } else {
                    dimensionListener
                }
                if (listener == comparable) {
                    toRemove = dimensionListener
                }
            }
            if (toRemove != null) {
                val removed = listeners.remove(toRemove)
//                    assert(removed) { listener }
            }
        }
    }

    override fun removeDimensionListeners() {
        listeners.clear()
    }

    /** Tells the listeners that the rows shown changed. */
    protected fun notifyDimensionChanged(event: DimensionEvent<Row>) {
        listeners.tellAll { it.dimensionChanged(event) }
    }

    /** Tells the listeners that the number of selected rows changed. */
    protected fun notifySelectedCountChanged() {
        listeners.tellAll { it.selectedCountChanged() }
    }

    /** Is told when a dimension filters other rows than before: the [SubsetDataFrame] it belongs to. */
    interface FilteringCallback<R> {
        /** The dimension filters other rows than before. */
        fun filteringChanged(event: FilteringEvent<R>)
    }

    /** The rows that a dimension now leaves out ([filtered]) and those that it now keeps ([unfiltered]). */
    class FilteringEvent<Row>(dimension: Dimension<Row>, filtered: Iterable<Row>, unfiltered: Iterable<Row>) {
        /**
         * The rows the dimension now leaves out and those it now keeps, as addresses of the unfiltered data frame
         * ([dataFrame]), sorted (null: none).
         */
        var filteredIndices: IndicesSupplier? = null
            private set
        /** The addresses of the rows that the dimension now keeps, sorted (null: none). */
        var unfilteredIndices: IndicesSupplier? = null
            private set

        constructor(dimension: Dimension<Row>, dataFrame: DataFrame<Row, *, *>, filtered: IndicesSupplier, unfiltered: IndicesSupplier) :
            this(dimension, IndicesIterable(dataFrame, filtered), IndicesIterable(dataFrame, unfiltered)) {
            filteredIndices = filtered
            unfilteredIndices = unfiltered
        }

        private val dimension: Dimension<Row>
        /** The rows that the dimension now leaves out. */
        val filtered: Iterable<Row>
        /** The rows that the dimension now keeps. */
        val unfiltered: Iterable<Row>
        /** The dimension whose filter changed. */
        fun getDimension(): Dimension<Row> {
            return dimension
        }

        init {
            this.dimension = dimension
            this.filtered = filtered
            this.unfiltered = unfiltered
        }
    }

    /** The keys of the rows of a data frame at some addresses. */
    class IndicesIterable<R>(private val dataFrame: DataFrame<R, *, *>, private val indices: IndicesSupplier) : Iterable<R> {
        constructor(dataFrame: DataFrame<R, *, *>, indices: IntArray?) : this(dataFrame, object : IndicesSupplier {
            override fun get(): IntArray? {
                return indices
            }
        }) {
        }

        /** The addresses, from the supplier (which may compute them: a diff of two sets of rows), null for none. */
        val addresses: IntArray? get() = indices.get()

        override fun iterator(): Iterator<R> {
            // The supplier asked once per iteration: those of the events compute the rows each time they are asked
            val v = indices.get()
            return object : MutableIterator<R> {
                var i = 0
                override fun hasNext(): Boolean {
                    return v != null && i < v.size
                }

                override fun next(): R {
                    val key = dataFrame.getRowKey(v!![i])
                    i++
                    return key
                }

                override fun remove() {
                    throw UnsupportedOperationException()
                }
            }
        }

        override fun toString(): String {
            return "IndicesIterable{" +
                    "indices=" + (if (indices.get() != null) indices.get()!!.size else "(null)") +
                    '}'
        }
    }

    /** Gives the addresses of rows, sorted, computed only if they are asked for (null: none). */
    interface IndicesSupplier {
        /** The addresses, null for none. */
        fun get(): IntArray?
    }

    private inner class WeakDimensionListener(listener: DimensionListener<Row>) : DimensionListener<Row> {
        private val l_ref: WeakReference<DimensionListener<Row>>
        override fun dimensionChanged(event: DimensionEvent<Row>) {
            val l: DimensionListener<Row>? = reference
            if (l != null) {
                l.dimensionChanged(event)
            } else {
                removeDimensionListener(this as DimensionListener<Row>)
            }
        }

        override fun selectedCountChanged() {
            val l: DimensionListener<Row>? = reference
            if (l != null) {
                l.selectedCountChanged()
            } else {
                removeDimensionListener(this as DimensionListener<Row>)
            }
        }

        internal val reference: DimensionListener<Row>?
            get() = l_ref.get()

        override fun toString(): String {
            val l: DimensionListener<Row>? = reference
            return if (l != null) {
                "Weak[$l]"
            } else {
                super.toString()
            }
        }

        init {
            l_ref = WeakReference<DimensionListener<Row>>(listener)
        }
    }

    init {
        listeners = copyOnWriteList<DimensionListener<Row>>()
    }
}