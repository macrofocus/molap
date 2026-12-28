/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

// toPlainDecimal against the JDK's BigDecimal, which gives the text the delimited writer wrote before
class PlainDecimalJvmTest {
    private fun expected(value: Double, digits: Int): String =
        BigDecimal(value, MathContext(digits, RoundingMode.HALF_EVEN)).stripTrailingZeros().toPlainString()

    private fun check(value: Double, digits: Int) {
        if (value.isNaN() || value.isInfinite()) return
        assertEquals(expected(value, digits), toPlainDecimal(value, digits), "$value at $digits digits")
    }

    @Test
    fun anyBitsAtTheWritersPrecisions() {
        val random = Random(20261216)
        repeat(100_000) {
            val value = Double.fromBits(random.nextLong())
            check(value, 15)
            check(value.toFloat().toDouble(), 6)
        }
    }

    @Test
    fun decimalsAsTypedAtEveryPrecision() {
        val random = Random(17)
        repeat(20_000) {
            val value = random.nextLong(-10_000_000_000L, 10_000_000_000L) / Math.pow(10.0, random.nextInt(0, 12).toDouble())
            for (digits in 1..17) check(value, digits)
        }
    }

    @Test
    fun tiesCarriesAndSubnormals() {
        val values = listOf(0.5, 1.5, 2.5, 0.125, 0.375, 9.5, 99.5, 999.5, 0.0, -0.0, Double.MIN_VALUE,
            -Double.MIN_VALUE, Double.MAX_VALUE, 2.2250738585072014E-308, 2.225073858507201E-308, 1e22, 1e23, 9.999999999999999e22)
        for (value in values) for (digits in 1..20) check(value, digits)
        for (exponent in -1074..1023) {
            check(Math.scalb(1.0, exponent), 15)
            check(Math.scalb(1.0, exponent) * 3, 15)
        }
    }
}
