/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cube

import org.molap.aggregates.aggregation.StdDevAggregation
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.columnStoreOf
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DistributiveStatisticsTest {
    private fun statistics(vararg values: Double) = DistributiveStatistics().apply { values.forEach { addValue(it) } }

    private fun assertClose(expected: Double, actual: Double?) = assertTrue(actual != null && abs(expected - actual) < 1e-12, "$actual, not $expected")

    /** The mean is 5, the squares of the differences to it add up to 32. */
    @Test
    fun ofValues() {
        val statistics = statistics(2.0, 4.0, 4.0, 4.0, 5.0, 5.0, 7.0, 9.0)
        assertClose(32.0, statistics.correctedSumOfSquares)
        assertClose(sqrt(32.0 / 7.0) / sqrt(8.0), statistics.standardErrorOfMean)
        assertClose(2.0 / 5.0, statistics.coefficientOfVariance)
    }

    @Test
    fun ofFewValues() {
        assertEquals(null, statistics().correctedSumOfSquares)
        assertEquals(null, statistics().standardErrorOfMean)
        assertEquals(null, statistics().coefficientOfVariance)
        assertEquals(0.0, statistics(3.0).correctedSumOfSquares)
        assertEquals(null, statistics(3.0).standardErrorOfMean)
        assertEquals(null, statistics(-1.0, 1.0).coefficientOfVariance)
    }

    /** Whose sum of squares less the square of their sum is just below 0, by rounding. */
    @Test
    fun ofValuesThatAreAllTheSame() {
        for (value in listOf(0.1, 0.7, 1.1, 3.3)) for (n in 2..20) {
            val statistics = statistics(*DoubleArray(n) { value })
            assertClose(0.0, statistics.correctedSumOfSquares)
            assertTrue(statistics.variance!! in 0.0..1e-12, "${statistics.variance}")
            assertTrue(statistics.standardDeviation!! in 0.0..1e-6, "${statistics.standardDeviation}")
            assertTrue(statistics.standardErrorOfMean!! < 1e-7)
            assertTrue(statistics.coefficientOfVariance!! < 1e-6)
        }
    }

    /** Of rows that are aggregated already: from their sums of squares, sums and counts. */
    @Test
    fun standardDeviationOfAggregatedRows() {
        fun standardDeviation(vararg values: Double): Any? {
            val rows = columnStoreOf(
                "squares" to DoubleColumn(DoubleArray(values.size) { values[it] * values[it] }),
                "sum" to DoubleColumn(values),
                "count" to IntColumn(IntArray(values.size) { 1 }),
            )
            @Suppress("UNCHECKED_CAST")
            val df = rows as DataFrame<Any?, Any?, Any?>
            val deviation = StdDevAggregation(df.getColumn("squares")!!, df.getColumn("sum"), df.getColumn("count"))
            val query = InMemoryCube(df).query(deviation)
            return query.getValue(query.groups!!.single() as Group, deviation)
        }
        assertClose(2.0, standardDeviation(2.0, 4.0, 4.0, 4.0, 5.0, 5.0, 7.0, 9.0) as Double?)
        for (value in listOf(0.1, 0.7, 1.1, 3.3)) for (n in 2..20) {
            val deviation = standardDeviation(*DoubleArray(n) { value }) as Double
            assertTrue(deviation in 0.0..1e-6, "$deviation for $n times $value")
        }
    }
}
