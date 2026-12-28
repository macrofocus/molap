/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

/**
 * A value for each bin of a dimension, such as the number of its rows or the sum of a column, of all rows and of those
 * that the filters of the other dimensions keep.
 *
 * @author Luc Girardin
 */
interface Group<Row, Bin> {
    /** Adds the [row] to its [bin], as a filter keeps it again. */
    fun add(bin: Bin, row: Row)
    /** Removes the [row] from its bin [key], as a filter leaves it out. */
    fun remove(key: Bin, row: Row)
    /** The value of the bin [key], for the rows that the filters of the other dimensions keep; 0 if it has none. */
    fun getValue(key: Bin): Double

    /**
     * The highest value of a bin with every row, and with those that the other filters keep: 0 if none is above. It is
     * the scale of the bars drawn from 0, where a bin below 0 has none.
     */
    val maxValue: Double
    /** The highest value of a bin, for the rows that the filters of the other dimensions keep; 0 if none is above. */
    val activeMaxValue: Double
    /** The sum of the numbers of all rows. */
    val sumValue: Double
    /** The sum of the numbers of the rows that the filters of the other dimensions keep. */
    val activeSumValue: Double
    /** Takes the values for all rows again, as if there were no filter. */
    fun reset()
}