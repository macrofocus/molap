/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.series

import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * A series of any values, held in an array, with integers from 0 as its keys.
 *
 * @author Luc Girardin
 */
class DefaultSeries<V> : AbstractSeries<Int, V>, MutableSeries<Int, V> {
    override val name: Any?
    private val values: Array<V>
    private val index: UniqueIndex<Int>
    override val type: KClass<out Any>

    constructor(values: Array<V>, name: Any? = null, type: KClass<out Any> = Any::class, index: UniqueIndex<Int> = IntegerRangeUniqueIndex(0, values.size - 1)) {
        this.values = values
        this.type = type
        this.name = name
        this.index = index
    }

    //    override val type: KClass<out Any>
//        get() = values.component1()!!::class

    override fun get(key: Int): V {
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

    override operator fun set(key: Int, value: V) {
        values[key] = value
    }

    override fun keys(): Iterable<Int> {
        return index.keys()
    }

//    fun <L> reindex(vararg keys: L?): Series<L?, V?>? {
//        return null
//    }

    /** The first [count] values. */
    fun head(count: Int): Series<Int, V> {
        return reindex(index.head(count))
    }

    /** The last [count] values, under their keys. */
    fun tail(count: Int): Series<Int, V> {
        val last = index.tail(count)
        return ReindexedSeries(this, last, size() - last.size)
    }

    /** The values under the keys of the [index], as many and in the same order. */
    fun <K> reindex(index: UniqueIndex<K>): Series<K, V> {
        return IndexedSeries<K, V>(name, values, index)
    }
}
