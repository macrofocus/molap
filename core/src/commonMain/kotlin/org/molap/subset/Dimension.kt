/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset


/**
 * A way to filter the rows of a [SubsetDataFrame], by the values of a column for example: those that all its dimensions
 * keep are in the subset.
 *
 * @author Luc Girardin
 */
interface Dimension<Row> {
    /** The name of the dimension, if it has one. */
    val name: String?
    /** Delays the changes of the filter, so that many in a row are made as one; null to make each at once. */
    var updateTimer: UpdateTimer?
    /**
     * The addresses of the rows that the dimension keeps, in the unfiltered data frame, sorted; null if it keeps them
     * all.
     */
    val activeIndices: IntArray?
    /** Whether the dimension counts the rows that the others keep ([reduce]). */
    val isReducable: Boolean
    /**
     * Counts the rows again among those that the filters of the other dimensions keep, given by their sorted addresses
     * (null: every row).
     */
    fun reduce(otherActiveIndices: IntArray?)

    /** What the filter of the dimension keeps, as a condition on its column; null when it keeps every row. */
    val clause: Clause? get() = null

    /** Whether the dimension filters rows at all (its [activeIndices] not null), without computing them. */
    val hasFilter: Boolean get() = activeIndices != null

    /** Whether the filter of the dimension leaves out the row at [address] of the unfiltered data frame. */
    fun isFilteredAt(address: Int): Boolean = activeIndices?.let { sortedIndexOf(it, address) < 0 } ?: false

    /**
     * The rows that the filters of the other dimensions now leave out ([filtered]) and those they now keep
     * ([unfiltered]), addresses in the unfiltered data frame, sorted: [reduce] given only what changed, by
     * [SubsetDataFrame] when it follows the filters by their changes.
     */
    fun reduceDelta(filtered: IntArray, unfiltered: IntArray) {}
    /** The values changed: what was computed from them is found again. */
    fun markDirty()

    /** The rows below are others (added, removed), not only their values ([markDirty]): their addresses changed. */
    fun rowsChanged() = markDirty()
    /** Finds the rows of each bin now, rather than when they are first needed. */
    fun materializeIndex()
    /** Stops filtering: every row is kept. */
    fun filterAll()
    /** Has the [listener] told of the changes of the dimension. */
    fun addDimensionListener(listener: DimensionListener<Row>)
    /** Has the [listener] told of the changes of the dimension for as long as something else refers to it. */
    fun addWeakDimensionListener(listener: DimensionListener<Row>)
    /** No longer tells the [listener]. */
    fun removeDimensionListener(listener: DimensionListener<Row>)
    /** No longer tells any listener. */
    fun removeDimensionListeners()
}