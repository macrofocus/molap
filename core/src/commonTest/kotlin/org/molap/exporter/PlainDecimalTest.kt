/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

import kotlin.test.Test
import kotlin.test.assertEquals

// The expected texts are those of java.math.BigDecimal(value, MathContext(n, HALF_EVEN)).stripTrailingZeros()
// .toPlainString(), which the delimited writer used before; PlainDecimalJvmTest compares with it on many more values.
class PlainDecimalTest {
    @Test
    fun doublesAt15Digits() {
        assertEquals("0.1", toPlainDecimal(0.1, 15))
        assertEquals("0.3", toPlainDecimal(0.1 + 0.2, 15))
        assertEquals("0.333333333333333", toPlainDecimal(1.0 / 3, 15))
        assertEquals("0.666666666666667", toPlainDecimal(2.0 / 3, 15))
        assertEquals("100000000000000000000", toPlainDecimal(1e20, 15))
        assertEquals("0.000000000123", toPlainDecimal(1.23e-10, 15))
        assertEquals("-2.5", toPlainDecimal(-2.5, 15))
        assertEquals("100", toPlainDecimal(100.0, 15))
        assertEquals("123456789012346000", toPlainDecimal(123456789012345678.0, 15))
        assertEquals("0." + "0".repeat(299) + "1", toPlainDecimal(1e-300, 15))
        assertEquals("0." + "0".repeat(323) + "494065645841247", toPlainDecimal(Double.MIN_VALUE, 15))
        assertEquals("179769313486232" + "0".repeat(294), toPlainDecimal(Double.MAX_VALUE, 15))
        assertEquals("0", toPlainDecimal(0.0, 15))
        assertEquals("0", toPlainDecimal(-0.0, 15))
        assertEquals("100000000000000000000000", toPlainDecimal(1e23, 15))
        assertEquals("1234.5", toPlainDecimal(1234.5, 15))
        assertEquals("3.14159265358979", toPlainDecimal(3.14159265358979, 15))
    }

    @Test
    fun floatsAt6Digits() {
        assertEquals("0.1", toPlainDecimal(0.1f.toDouble(), 6))
        assertEquals("0.333333", toPlainDecimal((1f / 3).toDouble(), 6))
        assertEquals("16777200", toPlainDecimal(16777217f.toDouble(), 6))
        assertEquals("340282" + "0".repeat(33), toPlainDecimal(Float.MAX_VALUE.toDouble(), 6))
        assertEquals("-7.5", toPlainDecimal(-7.5, 6))
    }

    @Test
    fun tiesGoToEven() {
        assertEquals("0.12", toPlainDecimal(0.125, 2))
        assertEquals("2", toPlainDecimal(2.5, 1))
        assertEquals("4", toPlainDecimal(3.5, 1))
        assertEquals("0.38", toPlainDecimal(0.375, 2))
        assertEquals("10", toPlainDecimal(9.5, 1))
    }

    @Test
    fun theWriterUsesIt() {
        assertEquals("0.3", DelimitedDataFrameWriter.numberToString(0.1 + 0.2))
        assertEquals("0.1", DelimitedDataFrameWriter.numberToString(0.1f))
        assertEquals("NaN", DelimitedDataFrameWriter.numberToString(Double.NaN))
        assertEquals("", DelimitedDataFrameWriter.numberToString(null))
    }
}
