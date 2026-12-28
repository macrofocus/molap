/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cube

import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The variance and the standard deviation in two passes: the mean of the squares less the square of
 * the mean cancelled, giving a negative variance (a standard deviation of NaN) or 0 for values far from 0.
 */
class UnivariateStatisticsVarianceTest {
    @Test
    fun equalValuesHaveNoSpread() {
        val statistics = UnivariateStatistics(listOf(0.1, 0.1, 0.1))
        // Not negative (-1.7e-18 before), at most the rounding of the mean
        val variance = statistics.variance!!
        assertTrue(variance >= 0 && variance < 1e-30, "variance $variance")
        assertEquals(0.0, statistics.stdDev!!, 1e-15)
        assertEquals(0.1, statistics.getSigma(1.0) as Double, 1e-15)
    }

    @Test
    fun valuesFarFromZeroKeepTheirSpread() {
        val statistics = UnivariateStatistics(listOf(1e9 + 0.5, 1e9 + 1.5, 1e9 + 2.5))
        assertEquals(2.0 / 3, statistics.variance!!, 1e-9)
        assertEquals(sqrt(2.0 / 3), statistics.stdDev!!, 1e-9)
    }

    @Test
    fun noValuesNoVariance() {
        assertEquals(null, UnivariateStatistics(listOf<Any?>(null, "a")).variance)
    }
}
