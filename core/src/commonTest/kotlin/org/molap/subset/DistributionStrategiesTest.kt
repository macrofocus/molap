/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The bins of the distributions: only the finite numbers are binned, and the sigma bins are
 * drawn where their rows are, from mean + (b − below) σ.
 */
class DistributionStrategiesTest {
    private val strategies: List<DistributionDimension.DistributionStrategy<Any?, Int>> = listOf(
        FixedDistributionStrategy(4, 0.0, 4.0),
        AutoSigmaDistributionStrategy(0, 0.0, 2.0, 1.0, 4.0),
        FixedSigmaDistributionStrategy(2, 0.0, 2.0, 1.0, 4.0),
    )

    @Test
    fun onlyFiniteNumbersAreBinned() {
        for (strategy in strategies) {
            val name = strategy::class.simpleName
            assertTrue(strategy.isBinnable(1.0), "$name: 1")
            assertFalse(strategy.isBinnable(Double.NaN), "$name: NaN")
            assertFalse(strategy.isBinnable(Double.POSITIVE_INFINITY), "$name: ∞")
            assertFalse(strategy.isBinnable(null), "$name: null")
        }
    }

    /** 2 × ((0.9 − 0.2) / 2) + 0.2 is 0.8999999999999999: a filter on the last bin left out the maximum. */
    @Test
    fun theLastFixedBinEndsAtTheMaximum() {
        val strategy = FixedDistributionStrategy<Any?>(2, 0.2, 0.9)
        assertEquals(0.9, strategy.getBinEndValue(1))
        assertEquals(strategy.getBinStartValue(1), strategy.getBinEndValue(0), "the bins next to each other")
    }

    @Test
    fun theSigmaBinsAreDrawnWhereTheirRowsAre() {
        // Values from 0.5 to 3, mean 1, σ 1: one bin below the mean, two above, from 0
        val strategy = AutoSigmaDistributionStrategy<Any?>(0, 0.5, 1.0, 1.0, 3.0)
        assertEquals(listOf(0.0, 1.0, 2.0, 3.0), (0..3).map { strategy.getBinStartValue(it) }, "the starts of the bins")
        assertEquals(0.0, strategy.minValue)
        assertEquals(3.0, strategy.maxValue)
        for (v in listOf(0.5, 0.99)) assertEquals(0, strategy.valueToBin(v), "$v")
        for (v in listOf(1.0, 1.5)) assertEquals(1, strategy.valueToBin(v), "$v")
        for (v in listOf(2.0, 3.0)) assertEquals(2, strategy.valueToBin(v), "$v: the maximum in the last bin")
        // A value in each bin is within the bounds drawn for it
        for (v in listOf(0.5, 1.2, 2.9)) {
            val bin = strategy.valueToBin(v)
            assertTrue(v >= strategy.getBinStartValue(bin) && v <= strategy.getBinEndValue(bin), "$v in bin $bin")
        }
    }

    @Test
    fun aValueAtMinusKSigmaStartsItsBin() {
        val strategy = AutoSigmaDistributionStrategy<Any?>(0, -2.0, 0.0, 1.0, 2.0)
        assertEquals(1, strategy.valueToBin(-1.0))
        assertEquals(0, strategy.valueToBin(-2.0))
    }

    @Test
    fun withoutSpreadOneBin() {
        val strategy = AutoSigmaDistributionStrategy<Any?>(0, 5.0, 5.0, 0.0, 5.0)
        assertEquals(0, strategy.valueToBin(5.0))
        assertTrue(strategy.minValue < 5.0 && strategy.maxValue > 5.0)
    }

    @Test
    fun theFixedSigmaBinsCheckTheirRange() {
        val strategy = FixedSigmaDistributionStrategy<Any?>(2, 0.0, 0.0, 1.0, 0.0)
        assertEquals(-2.0, strategy.minValue)
        assertEquals(2.0, strategy.maxValue)
        assertEquals(-1, strategy.valueToBin(-5.0), "below")
        assertEquals(-2, strategy.valueToBin(5.0), "above")
        assertEquals(1, strategy.valueToBin(-1.0))
        assertEquals(3, strategy.valueToBin(2.0), "the maximum in the last bin")
    }
}
