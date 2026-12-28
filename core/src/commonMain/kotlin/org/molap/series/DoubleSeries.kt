/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.series

import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * A series of doubles held in a primitive array, some of which may be missing.
 *
 * @author Luc Girardin
 */
class DoubleSeries : AbstractSeries<Int, Double?>, MutableSeries<Int, Double?> {
    override val name: Any?
    private val available: BooleanArray?
    private val values: DoubleArray
    private val index: UniqueIndex<Int>

    constructor(values: DoubleArray) {
        name = null
        this.values = values
        index = IntegerRangeUniqueIndex(0, values.size - 1)
        available = null
    }

    constructor(name: Any?, values: DoubleArray) {
        this.name = name
        this.values = values
        index = IntegerRangeUniqueIndex(0, values.size - 1)
        available = null
    }

    constructor(values: DoubleArray, available: BooleanArray?) {
        name = null
        this.values = values
        index = IntegerRangeUniqueIndex(0, values.size - 1)
        this.available = available
    }

    private constructor(values: DoubleArray, index: UniqueIndex<Int>) {
        name = null
        this.values = values
        this.index = index
        available = null
    }

    override val type: KClass<out Any>
        get() = Double::class

    override operator fun get(key: Int): Double? {
        return if (isNull(key)) null as Double? else values[key]
    }

    /** Whether the value of the [key] is missing. */
    fun isNull(key: Int): Boolean {
        return available != null && !available[key]
    }

    /** The value of the [key], of no meaning if it is missing ([isNull]). */
    fun getDouble(key: Int): Double {
        return values[key]
    }

    override fun getKey(i: Int): Int {
        return index.getKey(i)
    }

    override fun size(): Int {
        return index.size
    }

    override fun getAddress(key: Int): Int {
        return index.getAddress(key)
    }

    override operator fun set(key: Int, value: Double?) {
        if(value != null) {
            values[key] = value
            if(available != null) {
                available[key] = true
            } else {
                // ToDo: Exception?
            }
        } else {
            if(available != null) {
                available[key] = false
            } else {
                // ToDo: Exception?
            }
        }
    }

    override fun keys(): Iterable<Int> {
        return index.keys()
    }

    /** The values under these [keys], in the same order: at most as many as there are values. A view of this series. */
    fun <L> reindex(vararg keys: L): Series<L, Double?> {
        return reindex(DefaultUniqueIndex<L>(UniqueIndex.Duplicate.UseFirstWarn, *keys))
    }

    /** The first [count] values, under their keys. */
    fun head(count: Int): Series<Int, Double?> {
        return reindex(index.head(count))
    }

    /** The last [count] values, under their keys. */
    fun tail(count: Int): Series<Int, Double?> {
        val last = index.tail(count)
        return ReindexedSeries(this, last, size() - last.size)
    }

    /**
     * The values under the keys of the [index], in the same order: at most as many as there are values. A view of this
     * series.
     */
    fun <K> reindex(index: UniqueIndex<K>): Series<K, Double?> {
        return ReindexedSeries(this, index)
    }
}
