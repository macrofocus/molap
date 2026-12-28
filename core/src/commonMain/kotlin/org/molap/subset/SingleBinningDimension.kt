/*
 * Copyright (c) 2016 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.selection.MutableSelection

/**
 * A dimension whose rows are each in a single bin.
 *
 * @author Luc Girardin
 */
interface SingleBinningDimension<Row, Bin> : BinningDimension<Row, Bin> {
    /** Gives the bin of each row; the rows are put in their bins again when it changes. */
    var binningStrategy: SingleBinningStrategy<Row, Bin>?
    /** The bin of the [row]. */
    fun getBin(row: Row): Bin
    abstract override val filterExact: MutableSelection<Bin>?
    override fun filterExact(vararg bins: Bin)
    override fun filterExactIterable(bins: Iterable<Bin>)
    /** Gives the bin of a row. */
    interface SingleBinningStrategy<Row, Bin> : BinningDimension.BinningStrategy<Row, Bin> {
        /** The bin of the [row]. */
        fun rowToBin(row: Row): Bin
    }
}