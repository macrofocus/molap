/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.convert

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * NumberText.parseDouble and parseInt as String.toDouble and String.toInt on the JVM (correctly rounded): decimals of
 * every magnitude and length (the Longs of Clinger's fast path and of Eisel-Lemire, the doubles where they give up),
 * zeros and signs, integers of up to 19 digits and beyond, exponents, and texts that are not numbers.
 */
class NumberTextTest {
    private fun same(text: String) {
        val expected = text.toDoubleOrNull() ?: Double.NaN
        val actual = NumberText.parseDouble(text.toCharArray(), 0, text.length)
        assertEquals(expected.toRawBits(), actual.toRawBits(), text)
    }

    @Test
    fun decimalsAsToDouble() {
        val random = Random(23)
        val shapes = listOf<(Random) -> String>(
            { Double.fromBits(it.nextLong()).toString() },
            { (it.nextDouble() * Math.pow(10.0, it.nextInt(-45, 45).toDouble())).toString() },
            { String.format(java.util.Locale.ROOT, "%.${it.nextInt(0, 22)}f", it.nextDouble() * 1000) },
            { it.nextLong().toString() + "e" + it.nextInt(-60, 60) },
            { "0." + "0".repeat(it.nextInt(0, 25)) + (1..it.nextInt(1, 22)).joinToString("") { _ -> it.nextInt(10).toString() } },
            { (it.nextLong() ushr it.nextInt(0, 64)).toString() + "." + it.nextInt(0, 1000) },
            { it.nextDouble().toString() },
        )
        repeat(300_000) { same(shapes[it % shapes.size](random)) }
        for (text in listOf("0", "-0", "+0", "0.0", "-0.0", "00012", "000.000", ".5", "5.", "-.5e1", "1e308", "1e309", "4.9e-324", "2.2250738585072014E-308",
            "9007199254740993", "9223372036854775807", "18446744073709551615", "18446744073709551616", "1234567890123456789012345", "0.1e40", "1e-40",
            "1.7976931348623157e308", "1E5", "1e+5", "1e", "e5", ".", "-", "+", "1.2.3", "1,5", "NaN", "Infinity", "-Infinity", "0x10", "1e123456",
            "0.000000000000000000000000000000000000001", "123456789012345678e-10", "9999999999999999999e-40")) same(text)
    }

    @Test
    fun integersAsToLong() {
        fun check(text: String) {
            val s = "x$text".toCharArray()
            val v = NumberText.parseLong(s, 1, s.size)
            assertEquals(text.toLongOrNull(), if (NumberText.isLong(v, s, 1, s.size)) v else null, text)
        }
        for (text in listOf("0", "-0", "+7", "2147483648", "9007199254740993", "999999999999999999", "9223372036854775807", "-9223372036854775808", "9223372036854775808",
            "-9223372036854775809", "00000000000000000000012", "1.0", "1e3", "-", "+", "+-1", "x", "１２")) check(text)
        val random = Random(31)
        repeat(100_000) { check((random.nextLong() shr random.nextInt(64)).toString()) }
    }

    @Test
    fun integersAsToInt() {
        for (text in listOf("0", "-0", "+7", "2147483647", "-2147483648", "2147483648", "-2147483649", "99999999999", "1.0", "1e3", "-", "+", "１２", "0012")) {
            val expected = text.toIntOrNull()?.toLong() ?: NumberText.NOT_AN_INT
            assertEquals(expected, NumberText.parseInt(text.toCharArray(), 0, text.length), text)
        }
        val random = Random(29)
        repeat(100_000) {
            val v = random.nextInt()
            assertEquals(v.toLong(), NumberText.parseInt(v.toString().toCharArray(), 0, v.toString().length))
        }
    }
}
