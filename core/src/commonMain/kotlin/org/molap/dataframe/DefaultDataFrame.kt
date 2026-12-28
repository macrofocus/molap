/*
 * Copyright (c) 2021 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.aggregates.cuboid.Cuboid
import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import org.molap.series.MutableSeries
import org.molap.series.Series
import org.molap.series.SeriesFactory
import org.molap.platform.JsExportClass
import kotlin.reflect.KClass

/**
 * A copy of a data frame held in memory, column by column: its rows numbered from 0 and its columns named by the text
 * of their keys.
 *
 * @property series the columns, in order
 * @author Luc Girardin
 */
@JsExportClass
// Exported to JavaScript as it is: the types of its members that are not exportable are typed any in TypeScript
@Suppress("NON_EXPORTABLE_TYPE")
class DefaultDataFrame<R,C>(dataFrame: DataFrame<R,C,Any?>) : AbstractDataFrame<Int, String, Any?>() {
    override var rowIndex: UniqueIndex<Int>

    override var columnIndex: UniqueIndex<String>

    /** The columns, in order. */
    var series : Array<Series<Int, Any?>>

    init {
        this.rowIndex = IntegerRangeUniqueIndex(0, dataFrame.rowCount - 1)

        val columns = ArrayList<String>(dataFrame.columnCount)
        val series = ArrayList<Series<Int,Any?>>(dataFrame.columnCount)
        var c = 0
        for (column in dataFrame.columns()) {
            val columnKey = dataFrame.getColumnKey(c)
            if(columnKey != null) {
                val toString = columnKey.toString()
                val serie : Series<Int,Any?>? = createSeries(dataFrame, column)
                if(serie != null) {
                    columns.add(toString)
                    series.add(serie)
                }
            }
            c++
        }
        this.columnIndex = DefaultUniqueIndex<String>(*columns.toTypedArray())

        this.series = series.toTypedArray()
    }

    override fun getRowClass(row: Int): KClass<*> {
        return Any::class
    }

    override fun getColumnClass(column: String): KClass<out Any> {
        return series[columnIndex.getAddress(column)].type
    }

    override fun getValueAt(row: Int, column: String): Any? {
        return series[columnIndex.getAddress(column)][row]
    }

    override fun getColumn(column: String): Series<Int, Any?>? {
        val serie = series[getColumnAddress(column)]
        return serie
    }

    @Suppress("UNCHECKED_CAST")
    private fun createSeries(dataFrame: DataFrame<R,C,Any?>, column: C) : Series<Int, Any?>? {
        val columnClass: KClass<out Any> = dataFrame.getColumnClass(column)
        if (columnClass == Int::class) {
            val values = IntArray(dataFrame.rowCount)
            val available = BooleanArray(dataFrame.rowCount)
            for (r in 0 until dataFrame.rowCount) {
                val valueAt = dataFrame.getValueAt(dataFrame.getRowKey(r), column) as Int?
                if (valueAt != null) {
                    available[r] = true
                    values[r] = valueAt
                } else {
                    available[r] = false
                }
            }
            return SeriesFactory.createInteger(values, available) as MutableSeries<Int, Any?>
        } else if (columnClass == Long::class) {
            val values = LongArray(dataFrame.rowCount)
            val available = BooleanArray(dataFrame.rowCount)
            for (r in 0 until dataFrame.rowCount) {
                val valueAt = dataFrame.getValueAt(dataFrame.getRowKey(r), column) as Long?
                if (valueAt != null) {
                    available[r] = true
                    values[r] = valueAt
                } else {
                    available[r] = false
                }
            }
            return SeriesFactory.createLong(values, available) as MutableSeries<Int, Any?>
        } else if (columnClass == Float::class) {
            val values = FloatArray(dataFrame.rowCount)
            val available = BooleanArray(dataFrame.rowCount)
            for (r in 0 until dataFrame.rowCount) {
                val valueAt = dataFrame.getValueAt(dataFrame.getRowKey(r), column) as Float?
                if (valueAt != null) {
                    available[r] = true
                    values[r] = valueAt
                } else {
                    available[r] = false
                }
            }
            return SeriesFactory.createFloat(values, available) as MutableSeries<Int, Any?>
        } else if (columnClass == Double::class) {
            val values = DoubleArray(dataFrame.rowCount)
            val available = BooleanArray(dataFrame.rowCount)
            for (r in 0 until dataFrame.rowCount) {
                val valueAt = dataFrame.getValueAt(dataFrame.getRowKey(r), column) as Double?
                if (valueAt != null) {
                    available[r] = true
                    values[r] = valueAt
                } else {
                    available[r] = false
                }
            }
            return SeriesFactory.createDouble(values, available) as Series<Int, Any?>
        } else {
            val values: Array<Any?> = Array<Any?>(dataFrame.rowCount, {
                val valueAt: Any? = dataFrame.getValueAt(dataFrame.getRowKey(it), column)
                if (valueAt !== Cuboid.ALL) {
                    valueAt
                } else {
                    null
                }
            })
            return SeriesFactory.create<Any?>(values, columnClass) as Series<Int, Any?>
        }
    }
}