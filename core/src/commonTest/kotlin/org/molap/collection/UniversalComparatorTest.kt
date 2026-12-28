/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.collection

import kotlin.math.sign
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class UniversalComparatorTest {
    private val comparator = UniversalComparator()

    /** Two numbers of the same class compare as such (it cast the second to Nothing, which always threw). */
    @Test
    fun numbersOfTheSameClass() {
        assertTrue(comparator.compare(1.5 as Number, 2.5 as Number) < 0)
        assertTrue(comparator.compare(3 as Number, 2 as Number) > 0)
        assertEquals(0, comparator.compare(7L as Number, 7L as Number))
        // Beyond the precision of a Double: compared as Longs, not as their doubles
        assertTrue(comparator.compare(Long.MAX_VALUE as Number, (Long.MAX_VALUE - 1) as Number) > 0)
    }

    @Test
    fun numbersOfDifferentClasses() {
        assertTrue(comparator.compare(1 as Number, 1.5 as Number) < 0)
        assertEquals(0, comparator.compare(2 as Number, 2.0 as Number))
    }

    @Test
    fun anyValues() {
        assertEquals(listOf(null, 1, 2.5, "a", "b"), listOf("b", 2.5, null, "a", 1).sortedWith(comparator))
    }

    /** Numbers, then dates and the like, then texts: 9 came before 10, 10 before "5x" and "5x" before 9. */
    @Test
    fun numbersAndTexts() {
        val inOrder = listOf(null, -3, 0.5, 9, 10L, 12.5, false, true, 'c', "", "10", "5x", "9", "<1", "a", listOf(1), listOf(2))
        val random = Random(5)
        repeat(100) {
            assertEquals(inOrder, inOrder.shuffled(random).sortedWith(comparator))
        }
    }

    /** One order of all the values: the sign of each pair is that of their places, and those equal to one another are so to the others. */
    @Test
    fun oneOrder() {
        val values = listOf(
            null, Double.NEGATIVE_INFINITY, -3, -0.0, 0, 0.0, 0.0f, 0L, 0.5, 9, 9.0, 10L, 10, 1e300, Double.POSITIVE_INFINITY, Double.NaN, Float.NaN,
            9007199254740992L, 9007199254740993L, 9007199254740994L, 9007199254740992.0, 9007199254740994.0, Long.MAX_VALUE, Long.MAX_VALUE - 1, 9223372036854775808.0,
            Long.MIN_VALUE, -9223372036854775808.0, -9007199254740993L, -9007199254740992.0,
            false, true, 'a', 'b', Kind.A, Kind.B, Other.A, Other.B, Sized.SMALL, Sized.MEDIUM, Sized.LARGE, 1.seconds, 1.minutes, "", "0", "10", "9", "a", "true", "A", listOf(1), listOf(1, 2), setOf(1), Any(),
        )
        for (a in values) for (b in values) {
            assertEquals(comparator.compare(a, b).sign, -comparator.compare(b, a).sign, "$a, $b")
            for (c in values) {
                if (comparator.compare(a, b) <= 0 && comparator.compare(b, c) <= 0) {
                    val equal = comparator.compare(a, b) == 0 && comparator.compare(b, c) == 0
                    val sign = comparator.compare(a, c).sign
                    assertTrue(if (equal) sign == 0 else sign < 0, "$a, $b, $c: $sign")
                }
            }
        }
        assertTrue(comparator.compare(9007199254740993L, 9007199254740992.0) > 0)
        assertTrue(comparator.compare(Long.MAX_VALUE, 9223372036854775808.0) < 0)
    }

    private enum class Kind { A, B }

    private enum class Other { A, B }

    /** With a constant of a class of its own. */
    private enum class Sized {
        SMALL,
        MEDIUM { override fun toString(): String = "in between" },
        LARGE
    }
}
