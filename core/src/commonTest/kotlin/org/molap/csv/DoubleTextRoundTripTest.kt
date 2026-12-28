/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** The text of DoubleText reads back as the same double on every platform (against the JDK: DoubleTextTest). */
class DoubleTextRoundTripTest {
    private fun text(v: Double) = Utf8Text().also { DoubleText.append(v, it) }.toString()

    @Test
    fun readsBackTheSameDouble() {
        val random = Random(7)
        repeat(100_000) {
            val v = Double.fromBits(random.nextLong())
            if (v.isNaN()) return@repeat
            assertEquals(v, text(v).toDouble(), text(v))
        }
        assertEquals("0.4052601144456387", text(0.4052601144456387))
        assertEquals("1.0E7", text(1e7))
        assertEquals("-0.0", text(-0.0))
        assertEquals("4.9E-324", text(Double.MIN_VALUE))
        assertEquals("123.0", text(123.0))
    }

    @Test
    fun appendsIntegers() {
        for (v in listOf(0L, 7L, -7L, 10L, 99L, 100L, 1234567890123L, Long.MAX_VALUE, Long.MIN_VALUE, Int.MIN_VALUE.toLong())) {
            assertEquals(v.toString(), Utf8Text().also { it.appendLong(v) }.toString())
        }
        assertEquals("-2147483648", Utf8Text().also { it.appendLong(Int.MIN_VALUE.toLong()) }.toString())
    }
}
