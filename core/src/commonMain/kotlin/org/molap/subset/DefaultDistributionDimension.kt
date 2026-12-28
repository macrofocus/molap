/*
 * Copyright (c) 2016 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.selection.MutableSelection

/**
 * The dimension whose bins are intervals of the values of a column, given by a
 * [DistributionDimension.DistributionStrategy].
 *
 * @author Luc Girardin
 */
class DefaultDistributionDimension<Row, Column, Value, Bin>(
    dataFrame: SubsetDataFrame<Row, Column, Value>,
    private val column: Column,
    filteringCallback: FilteringCallback<Row>,
    selection: MutableSelection<Row>?,
    distributionStrategy: DistributionDimension.DistributionStrategy<Value, Bin>
) : DefaultBinningDimension<Row, Column, Value, Bin>(dataFrame, column, filteringCallback, selection, null),
    DistributionDimension<Row, Value, Bin> {
    override var distributionStrategy: DistributionDimension.DistributionStrategy<Value, Bin>? = null
        set(distributionStrategy) {
            if (this.distributionStrategy !== distributionStrategy) {
                field = distributionStrategy
                val binningStrategy: SingleBinningDimension.SingleBinningStrategy<Row, Bin> = object : SingleBinningDimension.SingleBinningStrategy<Row, Bin> {
                    override fun isBinnable(row: Row): Boolean {
                        return distributionStrategy!!.isBinnable(dataFrame.unfilteredDataFrame.getValueAt(row, column))
                    }

                    override fun rowToBin(row: Row): Bin {
                        return distributionStrategy!!.valueToBin(dataFrame.unfilteredDataFrame.getValueAt(row, column))
                    }
                }
                this.binningStrategy = binningStrategy
            }
        }

    override val binsColumn: Boolean get() = true

    /**
     * The bins chosen as ranges of numbers: from the start of each bin (included) to its end (excluded, but for the
     * last bin, which holds the maximum), the bins below and above the range of the strategy (-1 and -2, as every
     * strategy of molap numbers them) as open ranges, the ranges next to each other joined. In words only (bins) for
     * bins that are not numbered so, or an inverted filter. Bins of values ([DistributionDimension.DistributionStrategy.getBinValues])
     * as these values, or those left out: where such a bin is says nothing of the column.
     */
    override val clause: Clause?
        get() {
            if (!filterExact.isActive || isColumnGone) return super<DefaultBinningDimension>.clause
            val strategy = distributionStrategy ?: return super<DefaultBinningDimension>.clause
            val bins = chosenBins()
            val values = bins.mapNotNull { strategy.getBinValues(it) }
            if (values.size == bins.size) return Clause.Values(binnedColumn, values.flatten().distinct(), inverseFilter)
            if (inverseFilter || bins.any { it !is Int }) return super<DefaultBinningDimension>.clause
            val ranges = bins.map { bin ->
                when (bin as Int) {
                    -1 -> Clause.Ranges.Range(null, false, strategy.minValue, false)
                    -2 -> Clause.Ranges.Range(strategy.maxValue, false, null, false)
                    else -> {
                        val end = getBinEndValue(bin)
                        Clause.Ranges.Range(getBinStartValue(bin), true, end, end >= strategy.maxValue)
                    }
                }
            }.sortedWith(compareBy(nullsFirst()) { it.start })
            val joined = ArrayList<Clause.Ranges.Range>()
            for (range in ranges) {
                val last = joined.lastOrNull()
                if (last != null && last.end != null && range.start != null && last.end == range.start && (last.endIncluded || range.startIncluded)) {
                    joined[joined.size - 1] = Clause.Ranges.Range(last.start, last.startIncluded, range.end, range.endIncluded)
                } else {
                    joined += range
                }
            }
            return Clause.Ranges(binnedColumn, joined)
        }

    override fun getBinStartValue(bin: Bin): Double {
        return distributionStrategy!!.getBinStartValue(bin)
    }

    override fun getBinEndValue(bin: Bin): Double {
        return distributionStrategy!!.getBinEndValue(bin)
    }

    override val minValue: Double
        get() = distributionStrategy!!.minValue
    override val maxValue: Double
        get() = distributionStrategy!!.maxValue

    init {
        this.distributionStrategy = distributionStrategy
    }
}