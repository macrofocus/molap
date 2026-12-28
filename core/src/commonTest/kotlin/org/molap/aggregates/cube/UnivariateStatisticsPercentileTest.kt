/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cube

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * The percentiles read from the values sorted once: each percentile copied the n values, boxed, into
 * a new array and selected in it, although they were sorted; an application may read a dozen of them for every column
 * at each paint.
 */
class UnivariateStatisticsPercentileTest {
    @Test
    fun thePercentilesOfRType7() {
        val statistics = UnivariateStatistics((1..10).shuffled(Random(3)))
        // R: quantile(1:10, c(0, 0.25, 0.5, 0.9, 1)) (type 7)
        assertEquals(listOf(1.0, 3.25, 5.5, 9.1, 10.0), listOf(0.0, 25.0, 50.0, 90.0, 100.0).map { statistics.getPercentile(it)!! })
        assertEquals(5.5, statistics.median!!.toDouble())
    }

    @Test
    fun everyEstimationAsTheFormerSelection() {
        val random = Random(5)
        val values = List(1_001) { if (it % 10 == 0) random.nextInt(0, 5).toDouble() else random.nextDouble(-100.0, 100.0) }
        val statistics = UnivariateStatistics(values + listOf(null, "a", Double.NaN, Double.POSITIVE_INFINITY))
        for (type in UnivariateStatistics.EstimationType.entries) {
            for (p in listOf(0.0, 0.5, 2.5, 10.0, 25.0, 33.3, 50.0, 75.0, 90.0, 97.5, 99.5, 100.0)) {
                val expected = type.evaluate(values.toDoubleArray(), p, KthSelector())
                assertEquals(expected, statistics.getPercentile(type, p)!!, "$type at $p")
            }
        }
        // Twice the same: the sorted values left as they were
        assertEquals(statistics.getPercentile(37.0), statistics.getPercentile(37.0))
    }

    @Test
    fun theSmallestAndLargestAsGiven() {
        val statistics = UnivariateStatistics(listOf(3, 1, 2, 1.0, 3.0, null))
        // The first of the smallest and the last of the largest, as the stable sort of the numbers kept them
        assertEquals(1, statistics.minimum)
        assertEquals(3.0, statistics.maximum)
        assertEquals(5L, statistics.count)
        assertEquals(null, UnivariateStatistics(emptyList()).minimum)
        assertEquals(null, UnivariateStatistics(emptyList()).getPercentile(50.0))
    }

    @Test
    fun aPercentileIsReadNotSelected() {
        val random = Random(7)
        val statistics = UnivariateStatistics(List(200_000) { random.nextDouble() })
        statistics.getPercentile(50.0)
        val start = TimeSource.Monotonic.markNow()
        var sum = 0.0
        repeat(2_000) { sum += statistics.getPercentile(it % 101.0)!! }
        val elapsed = start.elapsedNow().inWholeMilliseconds
        assertTrue(sum > 0)
        // A copy and a selection of the 200,000 values each: seconds
        assertTrue(elapsed < 500, "2,000 percentiles of 200,000 values in $elapsed ms")
    }
}
