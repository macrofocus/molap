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

class CopyOnWriteListTest {
    @Test
    fun mutationDuringIterationSeesSnapshot() {
        val list = copyOnWriteList<String>()
        list.addAll(listOf("a", "b", "c"))
        val seen = mutableListOf<String>()
        for (e in list) {
            seen.add(e)
            // What a weak listener whose referent was collected does: removing itself while being notified
            if (e == "a") list.remove("a")
            if (e == "b") list.add("d")
        }
        assertEquals(listOf("a", "b", "c"), seen)
        assertEquals(listOf("b", "c", "d"), list.toList())
    }

    @Test
    fun listOperations() {
        val list = CopyOnWriteList<Int>()
        list.add(1); list.add(3); list.add(1, 2); list.add(0, 0)
        assertEquals(listOf(0, 1, 2, 3), list)
        assertEquals(2, list.set(2, 20))
        assertEquals(20, list.removeAt(2))
        assertEquals(listOf(0, 1, 3), list)
        assertEquals(listOf(3, 1, 0), list.asReversed().toList())
        list.addAll(listOf(4, 5, 6))
        list.addAll(1, listOf(7, 8))
        assertEquals(listOf(0, 7, 8, 1, 3, 4, 5, 6), list)
        assertEquals(true, list.removeAll(listOf(7, 8, 9)))
        assertEquals(false, list.remove(9))
        assertEquals(true, list.retainAll(listOf(0, 1, 6)))
        assertEquals(listOf(0, 1, 6), list)
        list.clear()
        assertEquals(0, list.size)
        assertFailsWith<IndexOutOfBoundsException> { list[0] }
        assertFailsWith<UnsupportedOperationException> { CopyOnWriteList<Int>().apply { add(1) }.iterator().apply { val _ = next() }.remove() }
    }

    /** Listeners added and removed by several threads at once (one after the other in the browser): each is there, and only once. */
    @Test
    fun changesInParallel() {
        repeat(20) {
            for (list in listOf<MutableList<Int>>(CopyOnWriteList(), copyOnWriteList())) {
                list.addAll(-100..-1)
                val changed = (0 until 1000).toList().mapInParallel { i -> list.add(i) && (i % 10 != 0 || list.remove(-1 - i / 10)) }
                assertEquals(1000, changed.count { it })
                assertEquals((0 until 1000).toList(), list.sorted())
            }
        }
    }
}
