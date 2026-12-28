/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConcurrentLinkedHashSetTest {
    @Test
    fun keepsTheOrderAndTheElementsOnce() {
        val set = ConcurrentLinkedHashSet<Int>()
        assertTrue(set.add(3))
        assertTrue(set.add(1))
        assertFalse(set.add(3))
        set.addAll(listOf(2, 1, 5))
        assertEquals(listOf(3, 1, 2, 5), set.toList())
        assertTrue(set.remove(1))
        assertEquals(listOf(3, 2, 5), set.toList())
        set.retainAll(listOf(5, 3))
        assertEquals(listOf(3, 5), set.toList())
        assertEquals(setOf(3, 5), set)
    }

    /** The iterators go through a snapshot: changing the set meanwhile does not fail them; their remove() removes from the set. */
    @Test
    fun iteratesASnapshot() {
        val set = ConcurrentLinkedHashSet<Int>()
        set.addAll(listOf(1, 2, 3))
        val seen = ArrayList<Int>()
        for (element in set) {
            seen.add(element)
            set.add(element + 10)
        }
        assertEquals(listOf(1, 2, 3), seen)
        assertEquals(6, set.size)
        val iterator = set.iterator()
        val _ = iterator.next()
        iterator.remove()
        assertEquals(listOf(2, 3, 11, 12, 13), set.toList())
    }

    /** Many elements in linear time: a quarter of a million in well under a second (O(n²) took seconds). */
    @Test
    fun addsManyElementsQuickly() {
        val set = ConcurrentLinkedHashSet<Int>()
        val start = System.nanoTime()
        for (i in 0 until 250_000) set.add(i)
        val _ = set.iterator().next()
        val millis = (System.nanoTime() - start) / 1e6
        assertEquals(250_000, set.size)
        assertTrue(millis < 1_000, "$millis ms")
    }

    @Test
    fun concurrentAdditions() {
        val set = ConcurrentLinkedHashSet<Int>()
        val threads = (0 until 4).map { t -> Thread { for (i in 0 until 10_000) set.add(t * 10_000 + i) } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(40_000, set.size)
        assertEquals(40_000, set.toSet().size)
    }
}
