/*
 * Copyright (c) 2017 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.collection.RandomAccessIterable
import org.molap.selection.MutableSelection

/**
 * A [Dimension] whose rows are in bins: it can be filtered by bins, and has for each bin the number of its rows, of
 * those that the filters keep and of those selected.
 *
 * @author Luc Girardin
 */
interface BinningDimension<Row, Bin> : Dimension<Row> {
    /** The bins, null as long as there is no strategy to find them. */
    val bins: RandomAccessIterable<Bin>?
    /** The bins with at least one row that the filters of the other dimensions keep. */
    val activeBins: RandomAccessIterable<Bin>?
    /** The selection of the rows, if there is one. */
    val selection: MutableSelection<Row>?
    /** The bins chosen, whose rows are kept; all rows are if none is chosen. */
    val filterExact: MutableSelection<Bin>?
    /** Keeps the rows of these [bins] only. */
    fun filterExact(vararg bins: Bin)
    /** Keeps the rows of these [bins] only. */
    fun filterExactIterable(bins: Iterable<Bin>)
    /** Whether the rows of the bins chosen are left out, and the others kept. */
    var inverseFilter: Boolean
    /** The bins that the [row] is in. */
    fun getBins(row: Row): Iterable<Bin>?
    /** The rows of the [bin] that no filter leaves out. */
    fun getRows(bin: Bin): Iterable<Row>?
    /** The value of each bin that the [reducer] computes, kept up to date with the filters. */
    fun getGroup(reducer: Reducer<Row, Bin>): Group<Row, Bin>
    /** The number of rows in the [bin]. */
    fun getDensity(bin: Bin): Double
    /** The number of rows in the [bin] that the filters of the other dimensions keep. */
    fun getActiveDensity(bin: Bin): Double
    /** The number of rows in the [bin] that the filters of the other dimensions leave out. */
    fun getFilterDensity(bin: Bin): Double
    /** The number of rows in the [bin] that are selected. */
    fun getSelectionDensity(bin: Bin): Double
    /** The number of rows of the bin that has the most of them. */
    val maxDensity: Double
    /** The highest number of rows of a bin that the filters of the other dimensions keep. */
    val maxActiveDensity: Double
    /** The number of rows of all bins. */
    val sumDensity: Double
    /** The number of rows of all bins that the filters of the other dimensions keep. */
    val sumActiveDensity: Double
    /**
     * The addresses of the rows that the dimension keeps, found by combining sorted arrays; null if it keeps them all.
     */
    val activeIndicesUsingArrays: IntArray?

    /** Chooses the rows that are in a bin. */
    interface BinningStrategy<Row, Bin> {
        /** Whether the [row] is in a bin. */
        fun isBinnable(row: Row): Boolean
    }
}