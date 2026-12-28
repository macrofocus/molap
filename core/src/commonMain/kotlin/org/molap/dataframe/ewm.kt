/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Exponentially weighted statistics of the numbers of a column, as pandas' `ewm`: `df.ewm(span = 10.0).mean("price")`.
 * The decay is given by exactly one of [alpha] (the smoothing factor, in (0, 1]), [span] (≥ 1: alpha = 2 / (span + 1)),
 * [com] (the centre of mass, ≥ 0: alpha = 1 / (1 + com)) or [halfLife] (> 0, in rows: alpha = 1 − exp(ln 0.5 /
 * halfLife)). With [adjust], the weights are those of a finite series (the first rows weigh less); without, the
 * recursion y = (1 − alpha) y' + alpha x. Nulls and NaN keep their row's weight in the decay unless [ignoreNulls]. A
 * row's result is null until [minPeriods] numbers (at least one) have been seen.
 */
fun <R, C> DataFrame<R, C, *>.ewm(
    alpha: Double? = null,
    span: Double? = null,
    com: Double? = null,
    halfLife: Double? = null,
    adjust: Boolean = true,
    ignoreNulls: Boolean = false,
    minPeriods: Int = 0,
): Ewm<R, C> = Ewm(this, emptyList(), smoothing(alpha, span, com, halfLife), adjust, ignoreNulls, minPeriods)

/** The smoothing factor of one of the four ways of giving it. */
internal fun smoothing(alpha: Double?, span: Double?, com: Double?, halfLife: Double?): Double {
    require(listOfNotNull(alpha, span, com, halfLife).size == 1) { "Give exactly one of alpha, span, com and halfLife" }
    return when {
        alpha != null -> alpha.also { require(it > 0 && it <= 1) { "alpha must be in (0, 1]: $it" } }
        span != null -> { require(span >= 1) { "span must be at least 1: $span" }; 2 / (span + 1) }
        com != null -> { require(com >= 0) { "com must be at least 0: $com" }; 1 / (1 + com) }
        else -> { require(halfLife!! > 0) { "halfLife must be positive: $halfLife" }; 1 - exp(ln(0.5) / halfLife) }
    }
}

/**
 * The exponentially weighted statistics of [DataFrame.ewm] (or of [GroupBy.ewm], each group decayed on its own, its
 * rows in their order): each adds a Double column [into] (the column itself by default), computed when first read
 * and again after any change of the data frame.
 *
 * @author Luc Girardin
 */
class Ewm<R, C> internal constructor(
    private val dataFrame: DataFrame<R, C, *>,
    private val keys: List<C>,
    val alpha: Double,
    val adjust: Boolean,
    val ignoreNulls: Boolean,
    val minPeriods: Int,
) {
    init {
        require(minPeriods >= 0) { "minPeriods must be at least 0: $minPeriods" }
    }

    /** The exponentially weighted mean. */
    fun mean(column: C, into: C = column): DataFrame<R, C, Any?> = statistic(column, into) { values, rows, out ->
        ExponentialMean(values, rows, out, alpha, adjust, ignoreNulls, maxOf(minPeriods, 1))
    }

    /** The exponentially weighted variance, unbiased unless [bias]. */
    fun variance(column: C, into: C = column, bias: Boolean = false): DataFrame<R, C, Any?> =
        statistic(column, into) { values, rows, out -> ExponentialVariance(values, rows, out, alpha, adjust, ignoreNulls, maxOf(minPeriods, 1), bias, root = false) }

    /** The exponentially weighted standard deviation, unbiased unless [bias]. */
    fun std(column: C, into: C = column, bias: Boolean = false): DataFrame<R, C, Any?> =
        statistic(column, into) { values, rows, out -> ExponentialVariance(values, rows, out, alpha, adjust, ignoreNulls, maxOf(minPeriods, 1), bias, root = true) }

    private fun statistic(column: C, into: C, decayed: (values: DoubleArray, rows: IntArray, out: DoubleArray) -> Decayed): DataFrame<R, C, Any?> {
        require(dataFrame.columnIndex.contains(column)) { "No column $column" }
        return dataFrame.withComputedColumn(into, Double::class) { df ->
            val (values, _) = df.doublesOf(column, share = true)
            val out = DoubleArray(values.size)
            val runs = runs(df.groups(keys))
            overGroups(runs.offsets) { from, to ->
                val run = decayed(values, runs.rows, out)
                for (g in from until to) {
                    val start = runs.offsets[g]
                    val end = runs.offsets[g + 1]
                    if (start < end) { run.start(start); inBlocks(start + 1, end, block = run) }
                }
            }
            DoubleColumn(out, nanMask(out))
        }
    }
}

/** A statistic of a run of rows, its state kept from one block of them to the next; NaN put where there is none. */
private abstract class Decayed : RowBlock {
    /** The first row of a run, at the position [first] of the rows. */
    abstract fun start(first: Int)
}

/** pandas' `ewma`. */
private class ExponentialMean(
    private val values: DoubleArray, private val rows: IntArray, private val out: DoubleArray,
    alpha: Double, private val adjust: Boolean, private val ignoreNulls: Boolean, private val minPeriods: Int,
) : Decayed() {
    private val oldFactor = 1 - alpha
    private val newWeight = if (adjust) 1.0 else alpha
    private var weighted = Double.NaN
    private var numbers = 0
    private var oldWeight = 1.0

    override fun start(first: Int) {
        weighted = values[rows[first]]
        numbers = if (weighted.isNaN()) 0 else 1
        oldWeight = 1.0
        out[rows[first]] = if (numbers >= minPeriods) weighted else Double.NaN
    }

    override fun rows(from: Int, to: Int) {
        val values = values
        val rows = rows
        val out = out
        val oldFactor = oldFactor
        val newWeight = newWeight
        val minPeriods = minPeriods
        var weighted = weighted
        var numbers = numbers
        var oldWeight = oldWeight
        for (p in from until to) {
            val row = rows[p]
            val x = values[row]
            val observed = !x.isNaN()
            if (observed) numbers++
            if (!weighted.isNaN()) {
                if (observed || !ignoreNulls) {
                    oldWeight *= oldFactor
                    if (observed) {
                        if (weighted != x) weighted = (oldWeight * weighted + newWeight * x) / (oldWeight + newWeight)
                        if (adjust) oldWeight += newWeight else oldWeight = 1.0
                    }
                }
            } else if (observed) {
                weighted = x
            }
            out[row] = if (numbers >= minPeriods) weighted else Double.NaN
        }
        this.weighted = weighted
        this.numbers = numbers
        this.oldWeight = oldWeight
    }
}

/** pandas' `ewmcov` of a column with itself, or its square root. */
private class ExponentialVariance(
    private val values: DoubleArray, private val rows: IntArray, private val out: DoubleArray,
    alpha: Double, private val adjust: Boolean, private val ignoreNulls: Boolean, private val minPeriods: Int,
    private val bias: Boolean, private val root: Boolean,
) : Decayed() {
    private val oldFactor = 1 - alpha
    private val newWeight = if (adjust) 1.0 else alpha
    private var mean = Double.NaN
    private var numbers = 0
    private var cov = 0.0
    private var sumWeight = 1.0
    private var sumWeight2 = 1.0
    private var oldWeight = 1.0

    private fun put(row: Int) {
        if (numbers < minPeriods) { out[row] = Double.NaN; return }
        val v = if (bias) cov else {
            val numerator = sumWeight * sumWeight
            val denominator = numerator - sumWeight2
            if (denominator > 0) numerator / denominator * cov else Double.NaN
        }
        out[row] = if (root) sqrt(v) else v
    }

    override fun start(first: Int) {
        mean = values[rows[first]]
        numbers = if (mean.isNaN()) 0 else 1
        cov = 0.0
        sumWeight = 1.0
        sumWeight2 = 1.0
        oldWeight = 1.0
        put(rows[first])
    }

    override fun rows(from: Int, to: Int) {
        for (p in from until to) {
            val row = rows[p]
            val x = values[row]
            val observed = !x.isNaN()
            if (observed) numbers++
            if (!mean.isNaN()) {
                if (observed || !ignoreNulls) {
                    sumWeight *= oldFactor
                    sumWeight2 *= oldFactor * oldFactor
                    oldWeight *= oldFactor
                    if (observed) {
                        val oldMean = mean
                        if (mean != x) mean = (oldWeight * oldMean + newWeight * x) / (oldWeight + newWeight)
                        cov = (oldWeight * (cov + (oldMean - mean) * (oldMean - mean)) + newWeight * (x - mean) * (x - mean)) / (oldWeight + newWeight)
                        sumWeight += newWeight
                        sumWeight2 += newWeight * newWeight
                        oldWeight += newWeight
                        if (!adjust) {
                            sumWeight /= oldWeight
                            sumWeight2 /= oldWeight * oldWeight
                            oldWeight = 1.0
                        }
                    }
                }
            } else if (observed) {
                mean = x
            }
            put(row)
        }
    }
}
