/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** DoubleText against the JDK's Double.toString (Schubfach since JDK 19): the same text for every double. */
class DoubleTextTest {
    private fun text(v: Double) = Utf8Text().also { DoubleText.append(v, it) }.toString()

    private fun check(v: Double) = assertEquals(v.toString(), text(v), "bits ${v.toRawBits().toString(16)}")

    @Test
    fun specialValuesAndBoundaries() {
        val values = listOf(
            0.0, -0.0, 1.0, -1.0, 0.1, 0.2, 0.3, 1.0 / 3, 2.0 / 3, 100.0, 1e7, 9999999.0, 9999999.999, 1e-3, 9.99e-4,
            0.001, 0.0010000000000000002, 123456789.0, 1e21, 1e22, 1e23, 5e-324, 1e-323, 2.2250738585072014E-308,
            2.225073858507201E-308, Double.MIN_VALUE, Double.MAX_VALUE, Double.NaN, Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY, 4.9e-324, 9007199254740992.0, 9007199254740993.0, 2.0e-3, 1.0E-5, 0.5, 0.25,
            123.456, -123.456, 1.7976931348623157E308, 2.0.pow(60), 2.0.pow(-60), 0.4052601144456387,
        )
        for (v in values) check(v)
    }

    @Test
    fun powersOfTwoAndTen() {
        for (e in -1074..1023) check(2.0.pow(e))
        for (e in -323..308) {
            check("1e$e".toDouble())
            check("9.999999999999999e$e".toDouble().takeIf { it.isFinite() } ?: 0.0)
        }
    }

    @Test
    fun randomDoubles() {
        val random = Random(42)
        repeat(2_000_000) {
            val v = Double.fromBits(random.nextLong())
            check(v)
        }
        repeat(1_000_000) { check(random.nextDouble()) }
        repeat(200_000) { check(random.nextDouble() * 1e7) }
        // short decimals, as most data holds
        repeat(200_000) { check(random.nextInt(-1_000_000, 1_000_000) / 100.0) }
        // subnormals
        repeat(200_000) { check(Double.fromBits(random.nextLong(1L, 1L shl 52))) }
    }

    private fun Double.pow(e: Int) = Math.pow(this, e.toDouble())
}
