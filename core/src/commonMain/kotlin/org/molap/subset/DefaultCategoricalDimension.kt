/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.selection.MutableSelection

/**
 * The dimension whose bins are the distinct values of a column, null included.
 *
 * @author Luc Girardin
 */
class DefaultCategoricalDimension<Row, Column, Value>(
    dataFrame: SubsetDataFrame<Row, Column, Value>,
    column: Column,
    filteringCallback: FilteringCallback<Row>,
    selection: MutableSelection<Row>?
) : DefaultBinningDimension<Row, Column, Value, Value>(dataFrame, column, filteringCallback, selection, null) {
    private inner class CategoricalBinningStrategy<Row, Column, Value>(dataFrame: SubsetDataFrame<Row, Column, Value>, column: Column) :
        SingleBinningDimension.SingleBinningStrategy<Row, Value> {
        private val dataFrame: SubsetDataFrame<Row, Column, Value>
        private val column: Column
        val minValue: Double
            get() = 0.0
        val maxValue: Double
            get() = bins!!.size().toDouble()

        override fun isBinnable(row: Row): Boolean {
            // True if null values are accepted
            return true
        }

        override fun rowToBin(row: Row): Value {
            return dataFrame.unfilteredDataFrame.getValueAt(row, column)
        }

        init {
            this.dataFrame = dataFrame
            this.column = column
        }
    }

    override val binsColumn: Boolean get() = true

    /** The values chosen (the bins are the values), or those left out when the filter is inverted. */
    override val clause: Clause?
        get() = when {
            isColumnGone -> null
            filterExact.isActive -> Clause.Values(binnedColumn, chosenBins(), inverseFilter)
            inverseFilter -> Clause.Values(binnedColumn, emptyList())
            else -> null
        }

    init {
        binningStrategy = CategoricalBinningStrategy<Row, Column, Value>(dataFrame, column)
    }
}