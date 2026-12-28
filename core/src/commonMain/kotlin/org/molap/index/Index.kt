/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.index

/**
 * The keys of the rows or of the columns of a data frame, in their order.
 *
 * @author Luc Girardin
 */
public interface Index<K> {
    /** The keys, in order. */
    fun keys(): Iterable<K>
    /** Whether the index has the [key]. */
    operator fun contains(key: K): Boolean
    /** The key at the position [i], from 0. */
    fun getKey(i: Int): K
    /** The number of keys. */
    val size: Int

    /** The keys in an array. */
    fun keysArray(): Array<Any?>?
}