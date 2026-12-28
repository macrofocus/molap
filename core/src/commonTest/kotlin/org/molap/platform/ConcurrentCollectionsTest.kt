/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.platform

import org.molap.dataframe.mapInParallel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** [concurrentMap], [concurrentLinkedHashSet] and [lock], changed by several threads at once. */
class ConcurrentCollectionsTest {
    private val many = (0 until 4000).toList()

    @Test
    fun aMap() {
        repeat(10) {
            val map = concurrentMap<Int, String>()
            many.mapInParallel { i ->
                map[i] = "$i"
                if (i % 100 == 0) for (value in map.values) assertEquals(true, value.toInt() in many.indices)
                if (i % 2 == 0) map.remove(i)
            }
            assertEquals(many.filter { it % 2 != 0 }.associateWith { "$it" }, map.toMap())
            assertEquals(2000, map.values.size)
        }
    }

    @Test
    fun aSet() {
        repeat(10) {
            val set = concurrentLinkedHashSet<Int>()
            many.mapInParallel { i ->
                set.add(i)
                if (i % 100 == 0) for (element in set) assertEquals(true, element in many.indices)
                if (i % 2 == 0) set.remove(i)
            }
            assertEquals(many.filter { it % 2 != 0 }, set.sorted())
        }
        val set = concurrentLinkedHashSet<String?>()
        set.addAll(listOf("c", null, "a", "b"))
        val iterator = set.iterator()
        repeat(2) { val _ = iterator.next() }
        iterator.remove()
        assertEquals(listOf("c", "a", "b"), set.toList())
        assertEquals(setOf("a", "b", "c"), set.toSet())
    }

    /** One thread at a time, which may take it again, also after a failure. */
    @Test
    fun aLock() {
        val monitor = Monitor()
        var count = 0
        repeat(10) {
            many.mapInParallel { i ->
                lock(monitor) { lock(monitor) { count++ } }
                if (i % 100 == 0) assertFailsWith<IllegalStateException> { lock(monitor) { throw IllegalStateException() } }
            }
        }
        assertEquals(10 * many.size, count)
    }
}
