/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.series.Series

/**
 * Sums the numbers of a series in each bin.
 *
 * @author Luc Girardin
 */
class SumReducer<Row, Bin>(series: Series<Row, Bin>) : Reducer<Row, Bin> {
    private val series: Series<Row, *>
    override fun add(sums: MutableMap<Bin, Double>, bin: Bin, row: Row): Double {
        var sum: Double = sums.getValue(bin)
        val value = getNumber(row)
        if (value != null) {
            sum += value.toDouble()
            sums.put(bin, sum)
        }
        return sum
    }

    override fun remove(sums: MutableMap<Bin, Double>, bin: Bin, row: Row): Double {
        var sum: Double = sums.getValue(bin)
        val value = getNumber(row)
        if (value != null) {
            sum -= value.toDouble()
            sums.put(bin, sum)
        }
        return sum
    }

    override fun getNumber(row: Row): Number? {
        val value = series[row]
        return if (value is Number) {
            value
        } else {
            null
        }
    }

    init {
        this.series = series
    }
}