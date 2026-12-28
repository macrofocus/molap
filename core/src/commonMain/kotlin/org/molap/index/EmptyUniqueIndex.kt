/*
 * Copyright (c) 2025 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.index

/**
 * The index without any key.
 *
 * @author Luc Girardin
 */
class EmptyUniqueIndex : AbstractUniqueIndex<Any?>() {
    override fun getAddress(key: Any?): Int {
        return 0
    }

    override fun head(count: Int): UniqueIndex<Any?> {
        return this
    }

    override fun tail(count: Int): UniqueIndex<Any?> {
        return this
    }

    override fun keepAddresses(addresses: IntArray): UniqueIndex<Any?> {
        return this
    }

    override fun contains(key: Any?): Boolean {
        return false
    }

    override fun getKey(i: Int): Any? {
        return null
    }

    override val size: Int
        get() = 0

    companion object {
        /** The only instance needed. */
        val instance: EmptyUniqueIndex = EmptyUniqueIndex()
    }
}
