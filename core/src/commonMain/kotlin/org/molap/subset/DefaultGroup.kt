/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.DataFrame
import org.molap.series.Series

/**
 * A [Group] whose value for each bin is kept up to date by a [Reducer], as rows are added and removed by the filters.
 *
 * @author Luc Girardin
 */
class DefaultGroup<Row, Bin> : Group<Row, Bin> {
    private val reducer: Reducer<Row, Bin>
    private var map: MutableMap<Bin, Double>
    private var activeMap: MutableMap<Bin, Double>
    private var max: Double? = null
    private var activeMax: Double? = null
    private var initialized = false

    /** Makes the group again if what it is made of changed ([fill]), before its values are read. */
    internal var settle: (() -> Unit)? = null
    override var sumValue: Double
        get() {
            settle?.invoke()
            return field
        }
        private set
    override var activeSumValue: Double
        get() {
            settle?.invoke()
            return field
        }
        private set

    constructor(initialCapacity: Int, reducer: Reducer<Row, Bin>, series: Series<Row, Bin>) {
        this.reducer = reducer
        activeMap = HashMap<Bin, Double>(initialCapacity, 0.5f).withDefault({ 0.0 })
        sumValue = 0.0
        for (row in series.keys()!!) {
            val value = series[row]
            add(value, row)
        }
        activeSumValue = sumValue
        map = HashMap(activeMap)
        initialized = true
    }

    constructor(
        initialCapacity: Int,
        reducer: Reducer<Row, Bin>,
        dataFrame: DataFrame<Row, *, *>,
        binningStrategy: SingleBinningDimension.SingleBinningStrategy<Row, Bin>?
    ) {
        this.reducer = reducer
        activeMap = HashMap<Bin, Double>(initialCapacity, 0.5f).withDefault({ 0.0 })
        map = activeMap
        sumValue = 0.0
        activeSumValue = 0.0
        fill(dataFrame, binningStrategy)
    }

    /** Every row of [dataFrame] in its bin, none without a [binningStrategy]. */
    internal fun fill(dataFrame: DataFrame<Row, *, *>, binningStrategy: SingleBinningDimension.SingleBinningStrategy<Row, Bin>?) {
        initialized = false
        activeMap = HashMap<Bin, Double>(map.size).withDefault({ 0.0 })
        max = null
        activeMax = null
        sumValue = 0.0
        if (binningStrategy != null) {
            for (row in dataFrame.rows()) {
                if (binningStrategy.isBinnable(row)) {
                    val value: Bin = binningStrategy.rowToBin(row)
                    add(value, row)
                }
            }
        }
        activeSumValue = sumValue
        map = HashMap(activeMap)
        initialized = true
    }

    constructor(
        initialCapacity: Int,
        reducer: Reducer<Row, Bin>,
        dataFrame: DataFrame<Row, *, *>,
        binningStrategy: MultiBinningDimension.MultiBinningStrategy<Row, Bin>
    ) {
        this.reducer = reducer
        activeMap = HashMap<Bin, Double>(initialCapacity, 0.5f).withDefault({ 0.0 })
        sumValue = 0.0
        for (row in dataFrame.rows()) {
            if (binningStrategy.isBinnable(row)) {
                val values: Array<Bin> = binningStrategy.rowToBins(row)
                for (i in values.indices) {
                    val value = values[i]
                    add(value, row)
                }
            }
        }
        activeSumValue = sumValue
        map = HashMap(activeMap)
        initialized = true
    }

    /** What the values of the bins are computed by. */
    protected fun getReducer(): Reducer<*, *> {
        return reducer
    }

    override fun add(bin: Bin, row: Row) {
        reducer.add(activeMap, bin, row)
        // Found again when next read: an amount added may be negative, and the other bins may be higher than this one
        activeMax = null
        val number: Number? = reducer.getNumber(row)
        if (number != null) {
            val d = number.toDouble()
            if (!initialized) {
                sumValue += d
            }
            activeSumValue += d
        }
    }

    override fun remove(key: Bin, row: Row) {
        reducer.remove(activeMap, key, row)
        activeMax = null
        val number: Number? = reducer.getNumber(row)
        if (number != null) {
            val d = number.toDouble()
            activeSumValue -= d
        }
    }

    /** The highest of [values], 0 when none is above (or every row is left out). */
    private fun highest(values: Map<Bin, Double>): Double {
        var highest = 0.0
        for (value in values.values) if (value > highest) highest = value
        return highest
    }

    override fun getValue(key: Bin): Double {
        settle?.invoke()
        return activeMap.get(key) ?: 0.0
    }

    override val maxValue: Double
        get() {
            settle?.invoke()
            return max ?: highest(map).also { max = it }
        }
    override val activeMaxValue: Double
        get() {
            settle?.invoke()
            return activeMax ?: highest(activeMap).also { activeMax = it }
        }

    override fun reset() {
        activeSumValue = sumValue
        activeMax = null
        // As when it was made: the reducers read the bins that have no value yet
        activeMap = HashMap(map).withDefault({ 0.0 })
    }
}