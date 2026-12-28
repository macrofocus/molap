/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/**
 * The minimum, maximum, sum and count of the numbers of a column, and their mean.
 *
 * @author Luc Girardin
 */
class ColumnStatistics(val min: Number?, val max: Number?, val sum: Double, val count: Long) {
    /** The mean of the numbers, NaN without any. */
    val mean: Double
        get() = sum / count

    override fun toString(): String {
        return "ColumnStatistics{" +
                "min=" + min +
                ", max=" + max +
                ", sum=" + sum +
                ", count=" + count +
                '}'
    }
}