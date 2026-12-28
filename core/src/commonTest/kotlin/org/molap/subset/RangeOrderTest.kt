/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RangeOrderTest {
    @Test
    fun oneOrder() {
        val inOrder = listOf<Any>(
            Double.NEGATIVE_INFINITY, -1, 0, 0.5, 9, RangeOrder.JustAbove(9), 9.5, 10L, Double.POSITIVE_INFINITY, Double.NaN, RangeOrder.JustAbove(Double.NaN),
            false, true, LocalDate(2026, 1, 2), LocalDate(2026, 1, 10), LocalDateTime(2026, 1, 1, 0, 0), RangeOrder.JustAbove(LocalDateTime(2026, 1, 1, 0, 0)),
            "", "10", "9", RangeOrder.JustAbove("9"), "9 ", "a",
        )
        for ((i, a) in inOrder.withIndex()) for ((j, b) in inOrder.withIndex()) {
            val c = RangeOrder.compare(a, b)
            assertTrue(if (i < j) c < 0 else if (i > j) c > 0 else c == 0, "$a, $b: $c")
        }
    }

    @Test
    fun equalNumbers() {
        assertEquals(0, RangeOrder.compare(9, 9.0))
        assertEquals(0, RangeOrder.compare(0.0, -0.0))
        assertEquals(0, RangeOrder.compare(RangeOrder.JustAbove(9), RangeOrder.JustAbove(9.0)))
    }

    /** In a column of one type, the values have their natural order only. */
    @Test
    fun columnsOfOneType() {
        // One constant has a body: it is of a class of its own
        assertTrue(RangeOrder.natural(Size.SMALL, Size.MEDIUM)!! < 0)
        assertTrue(RangeOrder.natural(Size.LARGE, Size.MEDIUM)!! > 0)
        assertTrue(RangeOrder.natural(9, 10.0)!! < 0)
        assertTrue(RangeOrder.natural(RangeOrder.JustAbove("9"), "9")!! > 0)
        val day = LocalDate(2026, 1, 2)
        for ((a, b) in listOf(9 to "10", "true" to true, 'a' to "a", day to "2026-01-02", day to LocalDateTime(2026, 1, 1, 0, 0), day to 5, listOf(1) to listOf(1), RangeOrder.JustAbove(9) to "9")) {
            assertNull(RangeOrder.natural(a, b), "$a, $b")
            assertNull(RangeOrder.natural(b, a), "$b, $a")
        }
        // Constants of two enums are not the same, though both the first
        assertTrue(RangeOrder.compare(Size.SMALL, Color.RED) != 0)
    }

    private enum class Color { RED }

    private enum class Size {
        SMALL,
        MEDIUM { override fun toString(): String = "in between" },
        LARGE
    }
}
