/*
 * Copyright (c) 2020 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.index

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class IndexTest {
    @Test
    fun simple() {
        val i1 = DefaultUniqueIndex(1, 2, 3, 4, 5)
        val i2 = DefaultUniqueIndex(1, 2, 3, 4, 5)

//        assertEquals(i1, i2)
    }

    /** A missing key names the key and the size of the index, not the whole index. */
    @Test
    fun missingKeyMessageLeavesOutTheIndex() {
        val index = DefaultUniqueIndex("alpha", "beta", "gamma")
        assertEquals(1, index.getAddress("beta"))
        val e = assertFailsWith<RuntimeException> { index.getAddress("delta") }
        assertEquals("Illegal key delta not found in an index of 3 keys", e.message)
    }

    /** Equal keys: one kept, the first or the last, the address of each key its position among those given. */
    @Test
    fun duplicateKeys() {
        fun index(duplicate: UniqueIndex.Duplicate) = DefaultUniqueIndex(duplicate, "a", "b", "a", "c").let { index -> index.keys().map { it to index.getAddress(it) } }
        val first = listOf("a" to 0, "b" to 1, "c" to 3)
        val last = listOf("b" to 1, "a" to 2, "c" to 3)
        assertEquals(first, index(UniqueIndex.Duplicate.UseFirst))
        assertEquals(first, index(UniqueIndex.Duplicate.UseFirstWarn))
        assertEquals(first, index(UniqueIndex.Duplicate.RemoveLast))
        assertEquals(last, index(UniqueIndex.Duplicate.UseLast))
        assertEquals(last, index(UniqueIndex.Duplicate.RemoveFirst))
        assertFailsWith<IllegalStateException> { index(UniqueIndex.Duplicate.ThrowException) }
        // a list keeps them all, each found at the first
        val list = DefaultUniqueIndex(mutableListOf("a", "b", "a", "c"))
        assertEquals(listOf("a" to 0, "b" to 1, "a" to 0, "c" to 3), list.keys().map { it to list.getAddress(it) })
    }
}
