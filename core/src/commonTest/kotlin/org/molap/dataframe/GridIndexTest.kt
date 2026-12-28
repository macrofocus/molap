/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.macrofocus.kts.geom.Envelope
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** The grid of envelopes: each envelope intersecting a box once, as by looking at them all. */
class GridIndexTest {
    private fun check(envelopes: Array<Envelope?>, boxes: List<Envelope>) {
        val grid = GridIndex(envelopes)
        assertEquals(envelopes.count { it != null }, grid.size)
        for (box in boxes) {
            val found = IntArrayList()
            grid.query(box, found)
            val expected = envelopes.indices.filter { envelopes[it]?.intersects(box) == true }
            assertEquals(expected, found.toIntArray().sorted(), "in $box")
        }
    }

    private fun Random.box(range: Double, size: Double): Envelope {
        val x = nextDouble(-range, range)
        val y = nextDouble(-range, range)
        return Envelope(x, x + size * nextDouble(), y, y + size * nextDouble())
    }

    @Test
    fun smallAndLargeEnvelopes() {
        val random = Random(7)
        // mostly small envelopes and points, some spanning much of the extent, some missing
        val envelopes = Array(3000) { i ->
            when {
                i % 97 == 0 -> null
                i % 50 == 0 -> random.box(100.0, 150.0)
                i % 3 == 0 -> random.box(100.0, 0.0)
                else -> random.box(100.0, 2.0)
            }
        }
        val boxes = List(500) { random.box(130.0, if (it % 10 == 0) 80.0 else 3.0) } +
            listOf(Envelope(-1e9, 1e9, -1e9, 1e9), Envelope(500.0, 600.0, 500.0, 600.0), Envelope(0.0, 0.0, 0.0, 0.0))
        check(envelopes, boxes)
    }

    @Test
    fun degenerateExtents() {
        val random = Random(8)
        // all on a line, all at one point, one envelope, none
        check(Array(200) { Envelope(it.toDouble(), it.toDouble(), 5.0, 5.0) }, List(100) { random.box(250.0, 20.0) } + Envelope(3.0, 3.0, 5.0, 5.0))
        check(Array(200) { Envelope(5.0, 5.0, it.toDouble(), it + 0.5) }, List(100) { random.box(250.0, 20.0) })
        check(Array(50) { Envelope(1.0, 1.0, 1.0, 1.0) }, listOf(Envelope(1.0, 1.0, 1.0, 1.0), Envelope(0.0, 0.5, 0.0, 0.5), Envelope(0.0, 2.0, 0.0, 2.0)))
        check(arrayOf(Envelope(0.0, 10.0, 0.0, 10.0)), listOf(Envelope(5.0, 6.0, 5.0, 6.0), Envelope(11.0, 12.0, 0.0, 1.0)))
        check(arrayOf(null, null), listOf(Envelope(0.0, 1.0, 0.0, 1.0)))
    }
}
