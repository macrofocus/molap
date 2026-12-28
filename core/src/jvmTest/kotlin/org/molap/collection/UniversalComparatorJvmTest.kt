/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.collection

import java.math.BigDecimal
import java.math.BigInteger
import java.time.LocalDate
import java.util.Date
import kotlin.math.sign
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UniversalComparatorJvmTest {
    private val comparator = UniversalComparator()

    /** The classes that share an order are at one place among the others, whatever the order the values come in. */
    @Test
    fun classesOfOneOrder() {
        val inOrder = listOf(
            7, true, java.sql.Timestamp(3), Date(5), java.sql.Date(7), java.sql.Timestamp(9), LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 2),
            Month.JAN, Month.FEB, Sized.SMALL, Sized.MEDIUM, Sized.LARGE, "2025-12-31",
        )
        for ((i, a) in inOrder.withIndex()) for ((j, b) in inOrder.withIndex()) {
            assertEquals((i - j).sign, comparator.compare(a, b).sign, "$a, $b")
        }
    }

    /** A Date, of milliseconds, is equal to a Timestamp within its own by its compareTo, but not the other way round. */
    @Test
    fun datesWithinAMillisecond() {
        fun timestamp(milliseconds: Long, microseconds: Int) = java.sql.Timestamp(milliseconds).also { it.nanos += microseconds * 1000 }
        val inOrder = listOf(Date(4), timestamp(4, 900), Date(5), timestamp(5, 1), timestamp(5, 2), java.sql.Date(6), timestamp(6, 500))
        for ((i, a) in inOrder.withIndex()) for ((j, b) in inOrder.withIndex()) {
            assertEquals((i - j).sign, comparator.compare(a, b).sign, "$a, $b")
        }
        assertEquals(0, comparator.compare(timestamp(5, 0), Date(5)))
    }

    @Test
    fun bigNumbers() {
        assertEquals(0, comparator.compare(9007199254740993L, BigInteger("9007199254740993")))
        assertEquals(0, comparator.compare(BigDecimal("0.1"), 0.1))
        assertTrue(comparator.compare(BigDecimal("0.2"), 0.1) > 0)
    }

    /** Of one superclass that is Comparable, yet not with each other. */
    @Test
    fun aClassThatDoesNotCompare() {
        val a = Left()
        val b = Right()
        assertTrue(comparator.compare(a, b) < 0)
        assertTrue(comparator.compare(b, a) > 0)
    }

    /** Of a class and one of its subclasses, which compares with its own only. */
    @Test
    fun aClassThatComparesOneWay() {
        for ((a, b) in listOf(Version(3) to Snapshot(5), Version(5) to Snapshot(3))) {
            assertTrue(comparator.compare(a, b) != 0)
            assertEquals(-comparator.compare(a, b).sign, comparator.compare(b, a).sign)
        }
    }

    private open class Version(val number: Int) : Comparable<Version> {
        override fun compareTo(other: Version): Int = number.compareTo(other.number)
    }

    private class Snapshot(number: Int) : Version(number) {
        override fun compareTo(other: Version): Int = super.compareTo(other as Snapshot)
    }

    private abstract class Side : Comparable<Side> {
        override fun compareTo(other: Side): Int = if (other::class == this::class) 0 else throw ClassCastException()
    }

    private class Left : Side()

    private class Right : Side()

    private enum class Month { JAN, FEB }

    private enum class Sized {
        SMALL,
        MEDIUM { override fun toString(): String = "in between" },
        LARGE
    }
}
