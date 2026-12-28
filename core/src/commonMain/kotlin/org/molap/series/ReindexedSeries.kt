/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.series

import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * The values of the [source] under other keys, those of the [index]: a view of it, of the same type. The first key has the
 * value at the position [first] of the source, and the others the values that follow it.
 *
 * @author Luc Girardin
 */
internal class ReindexedSeries<S, K, V>(
    private val source: Series<S, V>,
    private val index: UniqueIndex<K>,
    private val first: Int = 0,
    override val name: Any? = source.name,
) : AbstractSeries<K, V>() {
    init {
        require(first + index.size <= source.size()) { "${index.size} keys for ${source.size() - first} values" }
    }

    override val type: KClass<out Any> get() = source.type

    override fun get(key: K): V {
        val address = index.getAddress(key)
        if (address < 0) throw NoSuchElementException("No key $key")
        return source[source.getKey(first + address)]
    }

    override fun getKey(i: Int): K = index.getKey(i)

    override fun size(): Int = index.size

    override fun getAddress(key: K): Int = index.getAddress(key)

    override fun keys(): Iterable<K> = index.keys()
}
