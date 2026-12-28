/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

/**
 * [value] rounded to [significantDigits] significant digits, half to even, from its exact binary value; trailing zeros
 * removed and written without an exponent (`0.1`, `100000000000000000000`, `0.000000000123`, `-2.5`, `0`). The same text
 * as `java.math.BigDecimal(value, MathContext(significantDigits, RoundingMode.HALF_EVEN)).stripTrailingZeros()
 * .toPlainString()`, on every platform. NaN and the infinities are written as [Double.toString] writes them.
 */
internal fun toPlainDecimal(value: Double, significantDigits: Int): String {
    require(significantDigits > 0) { "significantDigits must be positive: $significantDigits" }
    if (value.isNaN() || value.isInfinite()) return value.toString()

    // value = ±mantissa × 2^exponent, exactly
    val bits = value.toBits()
    val negative = bits < 0
    val biasedExponent = ((bits ushr 52) and 0x7ffL).toInt()
    var mantissa = bits and 0xfffffffffffffL
    val exponent: Int
    if (biasedExponent == 0) {
        exponent = -1074
    } else {
        mantissa = mantissa or (1L shl 52)
        exponent = biasedExponent - 1075
    }
    if (mantissa == 0L) return "0"

    // Its exact decimal digits: value = ±digits × 10^decimalExponent (2^-n = 5^n × 10^-n)
    val natural = DecimalNatural(mantissa)
    var decimalExponent: Int
    if (exponent >= 0) {
        natural.multiplyByPower(2, exponent)
        decimalExponent = 0
    } else {
        natural.multiplyByPower(5, -exponent)
        decimalExponent = exponent
    }
    var digits = natural.toString()

    if (digits.length > significantDigits) {
        val kept = digits.substring(0, significantDigits)
        val next = digits[significantDigits]
        val restIsZero = (significantDigits + 1 until digits.length).all { digits[it] == '0' }
        val roundUp = next > '5' || (next == '5' && (!restIsZero || (kept.last() - '0') % 2 == 1))
        decimalExponent += digits.length - significantDigits
        digits = if (roundUp) incremented(kept) else kept
    }

    val end = digits.indexOfLast { it != '0' } + 1
    decimalExponent += digits.length - end
    digits = digits.substring(0, end)

    val text = StringBuilder(digits.length + 8)
    if (negative) text.append('-')
    if (decimalExponent >= 0) {
        text.append(digits)
        repeat(decimalExponent) { text.append('0') }
    } else {
        val point = digits.length + decimalExponent
        if (point > 0) {
            text.append(digits.substring(0, point)).append('.').append(digits.substring(point))
        } else {
            text.append("0.")
            repeat(-point) { text.append('0') }
            text.append(digits)
        }
    }
    return text.toString()
}

/** The decimal digits of [digits] plus one ("129" → "130", "999" → "1000"). */
private fun incremented(digits: String): String {
    val chars = digits.toCharArray()
    var i = chars.size - 1
    while (i >= 0) {
        if (chars[i] == '9') {
            chars[i] = '0'
            i--
        } else {
            chars[i] = chars[i] + 1
            return chars.concatToString()
        }
    }
    return "1" + chars.concatToString()
}

/** A natural number in limbs of nine decimal digits, least significant first: enough to expand a double exactly. */
private class DecimalNatural(value: Long) {
    private var limbs = IntArray(4)
    private var size = 0

    init {
        var v = value
        while (v > 0) {
            append((v % BASE).toInt())
            v /= BASE
        }
    }

    /** Multiplies by [base]^[power], [base] being 2 or 5, by the largest powers that fit in an Int. */
    fun multiplyByPower(base: Int, power: Int) {
        val step = if (base == 2) 30 else 13 // 2^30 and 5^13 are below 2^31
        var factor = 1L
        repeat(step) { factor *= base }
        var remaining = power
        while (remaining >= step) {
            multiply(factor)
            remaining -= step
        }
        if (remaining > 0) {
            var last = 1L
            repeat(remaining) { last *= base }
            multiply(last)
        }
    }

    private fun multiply(factor: Long) {
        var carry = 0L
        for (i in 0 until size) {
            val product = limbs[i] * factor + carry
            limbs[i] = (product % BASE).toInt()
            carry = product / BASE
        }
        while (carry > 0) {
            append((carry % BASE).toInt())
            carry /= BASE
        }
    }

    private fun append(limb: Int) {
        if (size == limbs.size) limbs = limbs.copyOf(size * 2)
        limbs[size++] = limb
    }

    override fun toString(): String {
        if (size == 0) return "0"
        val text = StringBuilder(size * 9)
        text.append(limbs[size - 1])
        for (i in size - 2 downTo 0) {
            val limb = limbs[i].toString()
            repeat(9 - limb.length) { text.append('0') }
            text.append(limb)
        }
        return text.toString()
    }

    private companion object {
        const val BASE = 1_000_000_000L
    }
}
