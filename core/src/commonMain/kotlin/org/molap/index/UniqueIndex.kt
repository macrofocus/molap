/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.index

import org.molap.index.Index

/**
 * An [Index] that has each key once, so that a key has an address: its position.
 *
 * @author Luc Girardin
 */
interface UniqueIndex<K> : Index<K> {
    /**
     * What [DefaultUniqueIndex] does with a key given several times: it has it once, the others are left out. The address
     * of a key is its position among all those given, also after one that is left out.
     */
    enum class Duplicate {
        /**
         * Keep the last item and leave out those before it, which is printed
         */
        RemoveFirst,

        /**
         * Keep the first item and leave out those after it
         */
        RemoveLast,

        /**
         * Keep the first item and leave out those after it, as [RemoveLast]
         */
        UseFirst,

        /**
         * Keep the first item and leave out those after it, as [UseFirst]: no warning is given
         */
        UseFirstWarn,

        /**
         * Keep the last item and leave out those before it, which is printed, as [RemoveFirst]
         */
        UseLast,

        /**
         * Throw an exception
         */
        ThrowException
    }

    /** The position of the [key], from 0. */
    fun getAddress(key: K): Int
    /** The first [count] keys. */
    fun head(count: Int): UniqueIndex<K>
    /** The last [count] keys. */
    fun tail(count: Int): UniqueIndex<K>
//    fun union(other: UniqueIndex<K>): UniqueIndex<K>
//    fun intersection(other: UniqueIndex<K>): UniqueIndex<K>
//    fun difference(other: UniqueIndex<K>): UniqueIndex<K>

    /**
     * An index of the keys at the [addresses], in their order. It may keep the array itself rather than a copy (where
     * the keys are the addresses): not to be changed afterwards.
     */
    fun keepAddresses(addresses: IntArray): UniqueIndex<K>
}