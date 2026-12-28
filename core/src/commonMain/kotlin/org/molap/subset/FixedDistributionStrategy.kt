/*
 * Copyright (c) 2016 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

/**
 * A number of bins of the same width between [minValue] and [maxValue], numbered from 0.
 *
 * @author Luc Girardin
 */
class FixedDistributionStrategy<Value>(private val numberOfBins: Int, override val minValue: Double, override val maxValue: Double) :
    DistributionDimension.DistributionStrategy<Value, Int> {
    override fun getBinStartValue(bin: Int): Double {
        return bin * ((maxValue - minValue) / numberOfBins) + minValue
    }

    /** The last bin ends at the maximum itself: computed as the others, it could end just below, and leave the maximum out. */
    override fun getBinEndValue(bin: Int): Double {
        return if (bin == numberOfBins - 1) maxValue else (bin + 1) * ((maxValue - minValue) / numberOfBins) + minValue
    }

    /** A finite number: NaN went to the first bin, an infinity overflowed. */
    override fun isBinnable(value: Value): Boolean {
        return value is Number && value.toDouble().isFinite()
    }

    override fun valueToBin(value: Value): Int {
//        return if (value != null) {
//            if (value is java.util.Date) {
//                val v: Double = (value as java.util.Date).getTime().toDouble()
//                if (v < minValue) return -1
//                if (v > maxValue) return -2
//                if (v == maxValue) return numberOfBins - 1
//                if (v == minValue) 0 else ((v - minValue) / ((maxValue - minValue) / numberOfBins)).toInt()
//            } else
//                if (value is Number) {
                val v = (value as Number).toDouble()
                if (v < minValue) return -1
                if (v > maxValue) return -2
                if (v == maxValue) return numberOfBins - 1
                // A value a few ulps below the maximum can round to bin n, a bin above the maximum
                if (v == minValue) return 0 else return ((v - minValue) / ((maxValue - minValue) / numberOfBins)).toInt().coerceAtMost(numberOfBins - 1)
//            } else {
//                null
//            }
//        } else {
//            null
//        }
    }
}