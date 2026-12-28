/*
 * Copyright (c) 2021 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.series

import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * A series of floats held in a primitive array, some of which may be missing.
 *
 * @author Luc Girardin
 */
class FloatSeries : AbstractSeries<Int, Float?>, MutableSeries<Int, Float?> {
    override val name: Any?
    private val available: BooleanArray?
    private val values: FloatArray
    private val index: UniqueIndex<Int>

    constructor(values: FloatArray) {
        name = null
        this.values = values
        index = IntegerRangeUniqueIndex(0, values.size - 1)
        available = null
    }

    constructor(name: Any?, values: FloatArray) {
        this.name = name
        this.values = values
        index = IntegerRangeUniqueIndex(0, values.size - 1)
        available = null
    }

    constructor(values: FloatArray, available: BooleanArray?) {
        name = null
        this.values = values
        index = IntegerRangeUniqueIndex(0, values.size - 1)
        this.available = available
    }

    private constructor(values: FloatArray, index: UniqueIndex<Int>) {
        name = null
        this.values = values
        this.index = index
        available = null
    }

    override val type: KClass<out Any>
        get() = Float::class

    override operator fun get(key: Int): Float? {
        return if (isNull(key)) null as Float? else values[key]
    }

    /** Whether the value of the [key] is missing. */
    fun isNull(key: Int): Boolean {
        return available != null && !available[key]
    }

    /** The value of the [key] as a double, of no meaning if it is missing ([isNull]). */
    fun getDouble(key: Int): Double {
        return values[key].toDouble()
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

    override operator fun set(key: Int, value: Float?) {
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
    fun <L> reindex(vararg keys: L): Series<L, Float?> {
        return reindex(DefaultUniqueIndex<L>(UniqueIndex.Duplicate.UseFirstWarn, *keys))
    }

    /** The first [count] values, under their keys. */
    fun head(count: Int): Series<Int, Float?> {
        return reindex(index.head(count))
    }

    /** The last [count] values, under their keys. */
    fun tail(count: Int): Series<Int, Float?> {
        val last = index.tail(count)
        return ReindexedSeries(this, last, size() - last.size)
    }

    /**
     * The values under the keys of the [index], in the same order: at most as many as there are values. A view of this
     * series.
     */
    fun <K> reindex(index: UniqueIndex<K>): Series<K, Float?> {
        return ReindexedSeries(this, index)
    }
}
