/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.index

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class IntegerListUniqueIndexTest {
    /** Checks every key and the values around them against a map of the keys to their addresses. */
    private fun check(keys: IntArray) {
        val index = IntegerListUniqueIndex(keys)
        val expected = HashMap<Int, Int>()
        keys.forEachIndexed { i, key -> expected[key] = i }
        val probes = keys.flatMap { listOf(it - 1, it, it + 1) } + listOf(Int.MIN_VALUE, Int.MAX_VALUE, 0)
        for (key in probes) {
            val address = expected[key]
            assertEquals(address != null, index.contains(key), "contains($key)")
            if (address != null) {
                assertEquals(address, index.getAddress(key), "getAddress($key)")
            } else {
                assertFailsWith<NoSuchElementException> { index.getAddress(key) }
            }
        }
    }

    @Test
    fun ascendingDense() = check(intArrayOf(3, 4, 7, 64, 65, 127, 128, 200))

    @Test
    fun ascendingSparse() = check(intArrayOf(-1_000_000_000, 0, 5, 1_000_000_000, Int.MAX_VALUE))

    @Test
    fun unsortedDense() = check(intArrayOf(14, 11, 12, 70, 3, -2))

    @Test
    fun unsortedSparse() = check(intArrayOf(Int.MAX_VALUE, Int.MIN_VALUE, 0, -7, 1 shl 30))

    @Test
    fun empty() {
        val index = IntegerListUniqueIndex(IntArray(0))
        assertFalse(index.contains(0))
        assertFailsWith<NoSuchElementException> { index.getAddress(0) }
    }

    @Test
    fun randomFilters() {
        val random = Random(42)
        for (density in listOf(0.001, 0.01, 0.1, 0.5, 0.99)) {
            val kept = (0 until 20_000).filter { random.nextDouble() < density }.toIntArray()
            check(kept)
            check(kept.reversedArray())
        }
    }

    @Test
    fun keepAddresses() {
        val range = IntegerRangeUniqueIndex(10, 19)
        val kept = range.keepAddresses(intArrayOf(1, 3, 4, 8))
        assertEquals(listOf(11, 13, 14, 18), kept.keys().toList())
        assertEquals(2, kept.getAddress(14))
        assertFalse(kept.contains(12))
        // Following keys are a range again
        val all = kept.keepAddresses(intArrayOf(1, 2))
        assertIs<IntegerRangeUniqueIndex>(all)
        assertEquals(listOf(13, 14), all.keys().toList())
        assertIs<IntegerRangeUniqueIndex>(range.keepAddresses(IntArray(10) { it }))
        assertTrue(range.keepAddresses(IntArray(0)).size == 0)
    }
}
