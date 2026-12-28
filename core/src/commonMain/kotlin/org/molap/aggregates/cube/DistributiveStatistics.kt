/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cube

import org.molap.dataframe.ColumnSlice
import org.molap.dataframe.DoubleColumn

import org.molap.units.Quantity
import org.molap.series.Series
import kotlin.math.sqrt

/**
 * The statistics that can be computed in one pass over the values, and combined from parts: count, count of the missing
 * values, sum, sum of squares, minimum and maximum, with the mean, variance and standard deviation that follow from
 * them.
 *
 * @author Luc Girardin
 */
class DistributiveStatistics() {
    //
    /** The number of values, those missing left out. */
    var count: Long = 0
        private set
    /** The number of missing values. */
    var countOfMissing: Long = 0
        private set
    /** The sum of the values, null without any. */
    var sum: Double? = null
        private set
    /** The sum of the squares of the values, null without any. */
    var uncorrectedSumOfSquares: Double? = null
        private set
    /** The least value, null without any. */
    var minimum: Number? = null
        private set
    /** The greatest value, null without any. */
    var maximum: Number? = null
        private set

    constructor(series: Series<Any?, *>) : this(series, series.keys()) {}
    constructor(series: Series<Any?, *>, keys: Iterable<Any?>?) : this(series, keys, null) {}
    constructor(
        series: Series<Any?, *>,
        keys: Iterable<*>?,
        filter: RowFilter<Any?>?
    ) : this() {
        for (row in keys!!) {
//            assert(row != null) { "Missing row for series $series" }
            if (filter == null || filter.accept(row)) {
                addCell(series.get(row))
            }
        }
    }

    /** Adds the value of a cell: a number, the amount of a quantity, null missing; anything else ignored. */
    fun addCell(value: Any?) {
        if (value != null) {
            if (value is Number) {
                addNumber(value)
            } else if (value is Quantity<*>) {
                addNumber(value.amount)
            }
        } else {
            addMissing()
        }
    }

    /** Counts the [value] in. */
    fun addNumber(value: Number) {
        var count: Long = this.count
        var countOfMissing: Long = this.countOfMissing
        var sum: Double? = this.sum
        var uncorrectedSumOfSquares: Double? = this.uncorrectedSumOfSquares
        var minimum: Number? = this.minimum
        var maximum: Number? = this.maximum

        val v: Double = value.toDouble()
        if (sum != null) {
            sum += v
        } else {
            sum = v
        }
        if (uncorrectedSumOfSquares != null) {
            uncorrectedSumOfSquares += v * v
        } else {
            uncorrectedSumOfSquares = v * v
        }
        if (minimum == null || v < minimum.toDouble()) {
            minimum = value
        }
        if (maximum == null || v > maximum.toDouble()) {
            maximum = value
        }
        count++

        this.count = count
        this.countOfMissing = countOfMissing
        this.sum = sum
        this.uncorrectedSumOfSquares = uncorrectedSumOfSquares
        this.minimum = minimum
        this.maximum = maximum
    }

//    constructor(matrix: Matrix<R?, C?>?) : this() {
//        for (row in matrix.rows()) {
//            for (column in matrix.columns()) {
//                if (matrix.isAvailable(row, column)) {
//                    val v: Double = matrix.getDouble(row, column)
//                    addValue(v)
//                } else {
//                    addMissing()
//                }
//            }
//        }
//    }

    /** Counts a missing value. */
    fun addMissing() {
        countOfMissing++
    }

    /** Counts the value [v] in. */
    fun addValue(v: Double) {
        var count: Long = this.count
        var countOfMissing: Long = this.countOfMissing
        var sum: Double? = this.sum
        var uncorrectedSumOfSquares: Double? = this.uncorrectedSumOfSquares
        var minimum: Number? = this.minimum
        var maximum: Number? = this.maximum

        if (sum != null) {
            sum += v
        } else {
            sum = v
        }
        if (uncorrectedSumOfSquares != null) {
            uncorrectedSumOfSquares += v * v
        } else {
            uncorrectedSumOfSquares = v * v
        }
        if (minimum == null || v < minimum.toDouble()) {
            minimum = v
        }
        if (maximum == null || v > maximum.toDouble()) {
            maximum = v
        }
        count++

        this.count = count
        this.countOfMissing = countOfMissing
        this.sum = sum
        this.uncorrectedSumOfSquares = uncorrectedSumOfSquares
        this.minimum = minimum
        this.maximum = maximum
    }

    /** Counts in the values that the other statistics were computed from. */
    fun add(distributiveStatistics: DistributiveStatistics) {
        var sum: Double? = this.sum
        var uncorrectedSumOfSquares: Double? = this.uncorrectedSumOfSquares
        var minimum: Number? = this.minimum
        var maximum: Number? = this.maximum

        count += distributiveStatistics.count
        countOfMissing += distributiveStatistics.countOfMissing

        val osum = distributiveStatistics.sum
        if (osum != null) {
            if (sum != null) {
                sum += osum
            } else {
                sum = osum
            }
        }
        val otherUncorrectedSumOfSquares = distributiveStatistics.uncorrectedSumOfSquares
        if (otherUncorrectedSumOfSquares != null) {
            if (uncorrectedSumOfSquares != null) {
                uncorrectedSumOfSquares += otherUncorrectedSumOfSquares
            } else {
                uncorrectedSumOfSquares = otherUncorrectedSumOfSquares
            }
        }
        val otherMinimum = distributiveStatistics.minimum
        if (minimum == null || otherMinimum != null && otherMinimum.toDouble() < minimum.toDouble()) {
            minimum = otherMinimum
        }
        val otherMaximum = distributiveStatistics.maximum
        if (maximum == null || otherMaximum != null && otherMaximum.toDouble() > maximum.toDouble()) {
            maximum = otherMaximum
        }

        this.sum = sum
        this.uncorrectedSumOfSquares = uncorrectedSumOfSquares
        this.minimum = minimum
        this.maximum = maximum
    }

    /** The mean of the values, null without any. */
    val mean: Double?
        get() = if (count > 0) {
            sum!! / count
        } else {
            null
        }

    /** The difference between the greatest and the least value, null without any value. */
    val range: Double?
        get() {
            var minimum: Number? = this.minimum
            var maximum: Number? = this.maximum
            if(maximum != null && minimum != null) {
                return maximum.toDouble() - minimum.toDouble()
            } else {
                return null;
            }
        }

    /** The sum of the squares of the differences between the values and their mean, null without any. */
    val correctedSumOfSquares: Double?
        // Rounding may take that of values that are all the same just below 0
        get() = if (count > 0) maxOf(0.0, uncorrectedSumOfSquares!! - sum!! * sum!! / count) else null

    /** The variance of the values, as those of a whole population; null without any. */
    val variance: Double?
        get() {
            val mean = mean
            return if (mean != null) {
                // Rounding may take that of values that are all the same just below 0
                maxOf(0.0, uncorrectedSumOfSquares!! / count - mean * mean)
            } else {
                null
            }
        }

    /** The standard deviation of the values, as those of a whole population; null without any. */
    val standardDeviation: Double?
        get() {
            val variance = variance
            return if (variance != null) {
                sqrt(variance)
            } else {
                null
            }
        }

    /**
     * The standard error of the mean: the standard deviation of the values, as those of a sample (their squares divided
     * by [count] - 1), divided by the square root of their number; null for fewer than two.
     */
    val standardErrorOfMean: Double?
        get() = if (count > 1) sqrt(correctedSumOfSquares!! / (count - 1) / count) else null

    /**
     * The coefficient of variation, a ratio and not a percentage: the standard deviation of the values, as those of a
     * whole population, divided by their mean; null without any value and for a mean of 0.
     */
    val coefficientOfVariance: Double?
        get() {
            val mean = mean
            return if (mean != null && mean != 0.0) sqrt(correctedSumOfSquares!! / count) / mean else null
        }

    override fun toString(): String {
        return "DistributiveStatistics{" +
                "count=" + count +
                ", countOfMissing=" + countOfMissing +
                ", sum=" + sum +
                ", uncorrectedSumOfSquares=" + uncorrectedSumOfSquares +
                ", minimum=" + minimum +
                ", maximum=" + maximum +
                ", mean=" + mean +
                ", variance=" + variance +
                ", stdDev=" + standardDeviation +
                '}'
    }

    /** Chooses the rows that the statistics are computed from. */
    interface RowFilter<R> {
        /** Whether the [row] is counted. */
        fun accept(row: R): Boolean
    }

    companion object {
        /**
         * The statistics of the values of the [slice] at the [addresses], as [DistributiveStatistics] of the series
         * of the column over those rows computes them: the doubles of a [DoubleColumn] added unboxed (they are added
         * as doubles anyway), the other values as they are.
         */
        fun of(slice: ColumnSlice, addresses: IntArray): DistributiveStatistics {
            val statistics = DistributiveStatistics()
            val column = slice.column
            if (column is DoubleColumn) {
                // as addValue for each, summed in primitives
                val values = column.values
                val remapped = slice.addresses
                var count = 0L
                var missing = 0L
                var sum = 0.0
                var squares = 0.0
                var min = 0.0
                var max = 0.0
                for (a in addresses) {
                    val r = if (remapped == null) a else remapped[a]
                    if (r < 0 || column.isNull(r)) {
                        missing++
                    } else {
                        val v = values[r]
                        if (count == 0L) { min = v; max = v } else { if (v < min) min = v; if (v > max) max = v }
                        sum += v
                        squares += v * v
                        count++
                    }
                }
                statistics.countOfMissing = missing
                if (count > 0) {
                    statistics.count = count
                    statistics.sum = sum
                    statistics.uncorrectedSumOfSquares = squares
                    statistics.minimum = min
                    statistics.maximum = max
                }
            } else {
                for (a in addresses) statistics.addCell(slice[a])
            }
            return statistics
        }
    }
}
