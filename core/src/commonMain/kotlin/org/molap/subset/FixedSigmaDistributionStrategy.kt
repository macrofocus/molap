/*
 * Copyright (c) 2018 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

/**
 * [numberOfBins] bins of one standard deviation [stdDev] on each side of the [mean]: from mean − Nσ to mean + Nσ, bin b
 * holding the values of [mean + (b − N) σ, mean + (b − N + 1) σ), the last its upper bound too; the values beyond are
 * out of the bins (-1 below, -2 above). Without spread (σ 0 or not finite), a single bin around the mean. Only the
 * finite numbers are binned.
 *
 * Before, NaN was binned, the values beyond ±Nσ got bins below 0 or from 2N (no range check), a value
 * at exactly −kσ went one bin too low (truncated rather than floored), and σ 0 gave no bin.
 *
 * @author Luc Girardin
 */
class FixedSigmaDistributionStrategy<Value>(
    numberOfBins: Int,
    @Suppress("UNUSED_PARAMETER") minValue: Double,
    private val mean: Double,
    stdDev: Double,
    @Suppress("UNUSED_PARAMETER") maxValue: Double,
) : DistributionDimension.DistributionStrategy<Value, Int> {
    private val bins = SigmaBins(mean, stdDev, below = numberOfBins, above = numberOfBins)

    override val minValue: Double
        get() = bins.minValue

    override val maxValue: Double
        get() = bins.maxValue

    override fun getBinStartValue(bin: Int): Double = bins.start(bin)

    override fun getBinEndValue(bin: Int): Double = bins.start(bin + 1)

    override fun isBinnable(value: Value): Boolean = value is Number && value.toDouble().isFinite()

    override fun valueToBin(value: Value): Int = if (value is Number) getSigmaLevel(value.toDouble()) else -3

    /** The bin of [v]; -1 below the bins, -2 above them. */
    fun getSigmaLevel(v: Double): Int = bins.bin(v)
}
