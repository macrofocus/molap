/*
 * Copyright (c) 2018 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import kotlin.math.ceil

/**
 * Bins of one standard deviation [stdDev] around the [mean], as many below and above it as cover the values from
 * [dataMinimum] to [dataMaximum]: bin b holds the values of [mean + (b − below) σ, mean + (b − below + 1) σ), the last
 * its upper bound too. The range of the strategy ([minValue], [maxValue]) is that of its bins. Without spread (σ 0 or
 * not finite), a single bin around the mean. Only the finite numbers are binned.
 *
 * Before, NaN was binned (below the first bin); the bins were drawn as equal slices of the range of
 * the values while their rows were binned around the mean, so that they were drawn where their rows were not; a value
 * at exactly −kσ went one bin too low (truncated rather than floored), the maximum could go one bin too high, and σ 0
 * gave no bin at all.
 *
 * @author Luc Girardin
 */
class AutoSigmaDistributionStrategy<Value>(
    @Suppress("UNUSED_PARAMETER") numberOfBins: Int,
    dataMinimum: Double,
    private val mean: Double,
    stdDev: Double,
    dataMaximum: Double,
) : DistributionDimension.DistributionStrategy<Value, Int> {
    private val bins = SigmaBins(
        mean, stdDev,
        below = if (stdDev > 0 && stdDev.isFinite()) ceil((mean - dataMinimum) / stdDev).toInt().coerceAtLeast(0) else 0,
        above = if (stdDev > 0 && stdDev.isFinite()) ceil((dataMaximum - mean) / stdDev).toInt().coerceAtLeast(0) else 1,
    )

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

/**
 * Bins of one [stdDev] around the [mean], [below] of them below it and [above] above: bin b from mean + (b − below) σ.
 * Without spread (σ 0 or not finite), a single bin of width 1 centered on the mean.
 *
 * @author Luc Girardin
 */
internal class SigmaBins(private val mean: Double, stdDev: Double, below: Int, above: Int) {
    private val spread = stdDev > 0 && stdDev.isFinite()
    private val width = if (spread) stdDev else 1.0
    private val below = if (spread) below else 0
    private val count = if (spread) maxOf(below + above, 1) else 1
    private val origin = if (spread) mean else mean - 0.5

    val minValue: Double
        get() = start(0)

    val maxValue: Double
        get() = start(count)

    fun start(bin: Int): Double = origin + (bin - below) * width

    fun bin(v: Double): Int {
        if (v < minValue) return -1
        if (v > maxValue) return -2
        return (kotlin.math.floor((v - origin) / width).toInt() + below).coerceIn(0, count - 1)
    }
}
