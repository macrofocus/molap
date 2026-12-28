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
 * A series of longs held in a primitive array, some of which may be missing.
 *
 * @author Luc Girardin
 */
class LongSeries : AbstractSeries<Int, Long?>, MutableSeries<Int, Long?> {
    override val name: Any?
    private val available: BooleanArray?
    private val values: LongArray
    private val index: UniqueIndex<Int>

    constructor(values: LongArray) {
        name = null
        this.values = values
        index = IntegerRangeUniqueIndex(0, values.size - 1)
        available = null
    }

    constructor(name: Any?, values: LongArray) {
        this.name = name
        this.values = values
        index = IntegerRangeUniqueIndex(0, values.size - 1)
        available = null
    }

    constructor(values: LongArray, available: BooleanArray?) {
        name = null
        this.values = values
        index = IntegerRangeUniqueIndex(0, values.size - 1)
        this.available = available
    }

    private constructor(values: LongArray, index: UniqueIndex<Int>) {
        name = null
        this.values = values
        this.index = index
        available = null
    }

    override val type: KClass<out Any>
        get() = Long::class

    override operator fun get(key: Int): Long? {
        return if (isNull(key)) null as Long? else values[key]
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

    override operator fun set(key: Int, value: Long?) {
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
    fun <L> reindex(vararg keys: L): Series<L, Long?> {
        return reindex(DefaultUniqueIndex<L>(UniqueIndex.Duplicate.UseFirstWarn, *keys))
    }

    /** The first [count] values, under their keys. */
    fun head(count: Int): Series<Int, Long?> {
        return reindex(index.head(count))
    }

    /** The last [count] values, under their keys. */
    fun tail(count: Int): Series<Int, Long?> {
        val last = index.tail(count)
        return ReindexedSeries(this, last, size() - last.size)
    }

    /**
     * The values under the keys of the [index], in the same order: at most as many as there are values. A view of this
     * series.
     */
    fun <K> reindex(index: UniqueIndex<K>): Series<K, Long?> {
        return ReindexedSeries(this, index)
    }
}
