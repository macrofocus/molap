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
 * A series of integers held in a primitive array, some of which may be missing.
 *
 * @author Luc Girardin
 */
class IntegerSeries : AbstractSeries<Int, Int?>, MutableSeries<Int, Int?> {
    override val name: Any?
    private val available: BooleanArray?
    private val values: IntArray
    private val index: UniqueIndex<Int>

    constructor(values: IntArray) {
        name = null
        this.values = values
        index = IntegerRangeUniqueIndex(0, values.size - 1)
        available = null
    }

    constructor(name: Any?, values: IntArray) {
        this.name = name
        this.values = values
        index = IntegerRangeUniqueIndex(0, values.size - 1)
        available = null
    }

    constructor(values: IntArray, available: BooleanArray?) {
        name = null
        this.values = values
        index = IntegerRangeUniqueIndex(0, values.size - 1)
        this.available = available
    }

    private constructor(values: IntArray, index: UniqueIndex<Int>) {
        name = null
        this.values = values
        this.index = index
        available = null
    }

    override val type: KClass<out Any>
        get() = Int::class

    override operator fun get(key: Int): Int? {
        return if (isNull(key)) null else values[key]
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

    override operator fun set(key: Int, value: Int?) {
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
    fun <L> reindex(vararg keys: L): Series<L, Int?> {
        return reindex(DefaultUniqueIndex<L>(UniqueIndex.Duplicate.UseFirstWarn, *keys))
    }

    /** The first [count] values, under their keys. */
    fun head(count: Int): Series<Int, Int?> {
        return reindex(index.head(count))
    }

    /** The last [count] values, under their keys. */
    fun tail(count: Int): Series<Int, Int?> {
        val last = index.tail(count)
        return ReindexedSeries(this, last, size() - last.size)
    }

    /**
     * The values under the keys of the [index], in the same order: at most as many as there are values. A view of this
     * series.
     */
    fun <K> reindex(index: UniqueIndex<K>): Series<K, Int?> {
        return ReindexedSeries(this, index)
    }
}
