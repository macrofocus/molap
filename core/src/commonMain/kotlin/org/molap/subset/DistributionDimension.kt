/*
 * Copyright (c) 2016 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

/**
 * A dimension whose bins are intervals of numbers, as those of a histogram.
 *
 * @author Luc Girardin
 */
interface DistributionDimension<Row, Value, Bin> : SingleBinningDimension<Row, Bin> {
    /** Gives the bin of each value; the rows are put in their bins again when it changes. */
    var distributionStrategy: DistributionStrategy<Value, Bin>?
    /** The least value of the bin [value]. */
    fun getBinStartValue(value: Bin): Double
    /** The value that the bin [value] ends at. */
    fun getBinEndValue(value: Bin): Double
    /** The value that the first bin starts at. */
    val minValue: Double
    /** The value that the last bin ends at. */
    val maxValue: Double

    /** Gives the bin of a value, and the interval that each bin covers. */
    interface DistributionStrategy<in Value, Bin> {
        /** The least value of the bin [value]. */
        fun getBinStartValue(value: Bin): Double
        /** The value that the bin [value] ends at. */
        fun getBinEndValue(value: Bin): Double
        /** The value that the first bin starts at. */
        val minValue: Double
        /** The value that the last bin ends at. */
        val maxValue: Double
        /** Whether the [value] is in a bin. */
        fun isBinnable(value: Value): Boolean
        /** The bin of the [value]. */
        fun valueToBin(value: Value): Bin

        /** The values of the column that are in the [bin], when it is one of values (a category); null when it is a range of numbers. */
        fun getBinValues(bin: Bin): List<Any?>? = null
    }
}