/*
 * Copyright (c) 2017 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.selection.MutableSelection
/**
 * A dimension whose rows may each be in several bins, as those of a column of tags.
 *
 * @author Luc Girardin
 */
interface MultiBinningDimension<Row, Bin> : BinningDimension<Row, Bin> {
    /** Gives the bins of each row; the rows are put in their bins again when it changes. */
    var binningStrategy: MultiBinningStrategy<Row, Bin>?
    override fun getBins(row: Row): Iterable<Bin>?
    abstract override val filterExact: MutableSelection<Bin>?
    override fun filterExact(vararg bins: Bin)
    override fun filterExactIterable(bins: Iterable<Bin>)
    /** The filter by the bins that are chosen, to be combined with others. */
    val defaultSortedArrayFilter: SortedArrayFilter<Bin>?
    /** A filter by the [bin], to be combined with others. */
    fun createSortedArrayFilter(bin: Bin): SortedArrayFilter<Bin>?
    /** Gives the bins of a row. */
    interface MultiBinningStrategy<Row, Bin> : BinningDimension.BinningStrategy<Row, Bin> {
        /** The bins of the [row]. */
        fun rowToBins(row: Row): Array<Bin>
    }

    /**
     * Chooses rows by their bins, and can be combined with other filters; [evaluate] gives the addresses of the rows it
     * keeps, sorted.
     */
    interface SortedArrayFilter<Bin> {
        /** The addresses of the rows that the filter keeps, sorted; null if it keeps them all. */
        fun evaluate(): IntArray?
        /** The filter that keeps the rows that this one or the [other] does. */
        fun or(other: SortedArrayFilter<Bin>): SortedArrayFilter<Bin>
        /** The filter that keeps the rows that this one or any of the [others] does. */
        fun or(others: Iterable<SortedArrayFilter<Bin>>): SortedArrayFilter<Bin>
        /** The filter that keeps the rows that both this one and the [other] do. */
        fun and(other: SortedArrayFilter<Bin>): SortedArrayFilter<Bin>
        /** The filter that keeps the rows that this one and all the [others] do. */
        fun and(others: Iterable<SortedArrayFilter<Bin>>): SortedArrayFilter<Bin>
    }
}