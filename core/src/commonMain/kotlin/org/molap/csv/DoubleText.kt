/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from Schubfach, Copyright 2018-2020 Raffaello Giulietti (MIT licence):
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.csv

import org.molap.platform.sharedLazy

/**
 * A double as the shortest decimal that reads back as the same double, plain from 10^-3 to 10^7, else as d.dddE±n: the
 * text that Double.toString gives on the JVM since Java 19. The digits are those of Raffaello Giulietti's Schubfach
 * algorithm ("The Schubfach way to render doubles", 2020): [append], [toDecimal] and [rop] are ported from the
 * DoubleToDecimal and MathUtils of his own sources (https://github.com/c4f7fcce9cb06515/Schubfach, as jackson-core has
 * them). Ours are the layout of the text ([chars]) and the table of the powers of ten (126 bits each), computed once,
 * with integers of many words, rather than written out. Kotlin/Native's Double.toString goes through a much slower
 * converter.
 *
 * @author Luc Girardin
 */
internal object DoubleText {
    /** The precision, in bits. */
    private const val P = 53
    /** The width of the exponent, in bits. */
    private const val W = 11
    /** The smallest exponent: a double is c 2^q. */
    private const val Q_MIN = (-1 shl (W - 1)) - P + 3
    /** The smallest significand of a normal double. */
    private const val C_MIN = 1L shl (P - 1)
    /** The subnormal doubles below it are scaled by ten. */
    private const val C_TINY = 3L
    /** The powers of ten of the table. */
    private const val K_MIN = -324
    private const val K_MAX = 292
    private const val BQ_MASK = (1 shl W) - 1
    private const val T_MASK = (1L shl (P - 1)) - 1
    private const val MASK_63 = (1L shl 63) - 1

    /** g1 and g0 of 10^-k for k from [K_MIN] to [K_MAX]: g = floor(β) + 1 for 10^-k = β 2^r, 2^125 ≤ β < 2^126. */
    private val table: LongArray by sharedLazy { powersOfTen() }

    fun append(value: Double, into: Utf8Text) {
        val bits = value.toRawBits()
        val t = bits and T_MASK
        val bq = (bits ushr (P - 1)).toInt() and BQ_MASK
        if (bq == BQ_MASK) {
            into.append(if (t != 0L) "NaN" else if (bits < 0) "-Infinity" else "Infinity")
            return
        }
        if (bits < 0) into.append('-')
        when {
            bq != 0 -> {
                // normal, mq = -q; an integer of at most 53 bits as it is
                val mq = -Q_MIN + 1 - bq
                val c = C_MIN or t
                val f = if (mq in 1 until P) c shr mq else 0L
                if (f != 0L && f shl mq == c) chars(f, 0, into) else toDecimal(-mq, c, 0, into)
            }
            t == 0L -> into.append("0.0")
            // subnormal
            t < C_TINY -> toDecimal(Q_MIN, 10 * t, -1, into)
            else -> toDecimal(Q_MIN, t, 0, into)
        }
    }

    /** The shortest decimal that rounds to c 2^q, the closest to it if there are several, times 10^[dk]. */
    private fun toDecimal(q: Int, c: Long, dk: Int, into: Utf8Text) {
        // the bounds of the decimals that round to it: excluded for an odd c
        val out = c.toInt() and 1
        val cb = c shl 2
        val cbr = cb + 2
        val cbl: Long
        val k: Int
        if (c != C_MIN || q == Q_MIN) {
            // the doubles before and after it at the same distance
            cbl = cb - 2
            k = flog10pow2(q)
        } else {
            cbl = cb - 1
            k = flog10threeQuartersPow2(q)
        }
        val h = q + flog2pow10(-k) + 2
        val g1 = table[(k - K_MIN) shl 1]
        val g0 = table[((k - K_MIN) shl 1) or 1]
        val vb = rop(g1, g0, cb shl h)
        val vbl = rop(g1, g0, cbl shl h)
        val vbr = rop(g1, g0, cbr shl h)
        val s = vb shr 2
        if (s >= 100) {
            // a digit less: s / 10 by a product
            val sp10 = 10 * multiplyHigh(s, 115_292_150_460_684_698L shl 4)
            val tp10 = sp10 + 10
            val upin = vbl + out <= sp10 shl 2
            val wpin = (tp10 shl 2) + out <= vbr
            if (upin != wpin) {
                chars(if (upin) sp10 else tp10, k, into)
                return
            }
        }
        val t = s + 1
        val uin = vbl + out <= s shl 2
        val win = (t shl 2) + out <= vbr
        if (uin != win) {
            chars(if (uin) s else t, k + dk, into)
            return
        }
        // both round to it: the closest, the even one if as close
        val cmp = vb - ((s + t) shl 1)
        chars(if (cmp < 0 || cmp == 0L && (s and 1L) == 0L) s else t, k + dk, into)
    }

    /** [cp] g 2^-127 rounded to odd, g = [g1] 2^63 + [g0]. */
    private fun rop(g1: Long, g0: Long, cp: Long): Long {
        val x1 = multiplyHigh(g0, cp)
        val y0 = g1 * cp
        val y1 = multiplyHigh(g1, cp)
        val z = (y0 ushr 1) + x1
        val vbp = y1 + (z ushr 63)
        return vbp or (((z and MASK_63) + MASK_63) ushr 63)
    }

    /** f 10^e written as Java writes a double: plain from 10^-3 to 10^7, else d.dddE±n. */
    private fun chars(f: Long, e: Int, into: Utf8Text) {
        var v = f
        // the trailing zeros dropped; the value is 0.d1d2…dn 10^exponent
        var dropped = 0
        while (v >= 10) {
            val tenth = v / 10
            if (tenth * 10 != v) break
            v = tenth
            dropped++
        }
        val n = digits(v)
        val exponent = e + dropped + n
        when {
            exponent in 1..7 -> {
                if (n > exponent) {
                    into.digits(v, n, exponent)
                } else {
                    into.digits(v, n, n)
                    repeat(exponent - n) { into.append('0') }
                    into.append('.')
                    into.append('0')
                }
            }
            exponent in -2..0 -> {
                into.append('0')
                into.append('.')
                repeat(-exponent) { into.append('0') }
                into.digits(v, n, n)
            }
            else -> {
                into.digits(v, n, 1)
                if (n == 1) {
                    into.append('.')
                    into.append('0')
                }
                into.append('E')
                into.appendLong((exponent - 1).toLong())
            }
        }
    }

    /** The number of decimal digits of [v] > 0. */
    private fun digits(v: Long): Int {
        var n = 1
        var power = 10L
        while (n < 19 && v >= power) {
            n++
            if (n < 19) power *= 10
        }
        return n
    }

    private fun flog10pow2(e: Int): Int = ((e.toLong() * 661_971_961_083L) shr 41).toInt()
    private fun flog10threeQuartersPow2(e: Int): Int = ((e.toLong() * 661_971_961_083L - 274_743_187_321L) shr 41).toInt()
    private fun flog2pow10(e: Int): Int = ((e.toLong() * 913_124_641_741L) shr 38).toInt()

    // ---- the table -------------------------------------------------------------------------------------------------

    private fun powersOfTen(): LongArray {
        val table = LongArray(2 * (K_MAX - K_MIN + 1))
        // 10^m for m from 0, little-endian words of 32 bits
        var power = intArrayOf(1)
        val powers = ArrayList<IntArray>()
        for (m in 0..maxOf(-K_MIN, K_MAX)) {
            powers.add(power)
            power = timesTen(power)
        }
        for (k in K_MIN..K_MAX) {
            var hi: Long
            var lo: Long
            if (k <= 0) {
                // 10^-k an integer: its first 126 bits, the others cut (floor)
                val p = powers[-k]
                val length = bitLength(p)
                hi = 0L
                lo = 0L
                for (i in 0 until 126) {
                    val bit = length - 1 - i
                    val b = if (bit >= 0 && testBit(p, bit)) 1L else 0L
                    hi = (hi shl 1) or (lo ushr 62)
                    lo = ((lo shl 1) and MASK_63) or b
                }
            } else {
                // 2^s / 10^k with s = 125 + bitLength(10^k): 126 bits of quotient, by long division
                val d = powers[k]
                val length = bitLength(d)
                var r = shiftLeft(intArrayOf(1), length - 1)
                hi = 0L
                lo = 0L
                for (i in 0 until 126) {
                    r = shiftLeft(r, 1)
                    val b = if (compare(r, d) >= 0) {
                        r = subtract(r, d)
                        1L
                    } else 0L
                    hi = (hi shl 1) or (lo ushr 62)
                    lo = ((lo shl 1) and MASK_63) or b
                }
            }
            // g = floor(β) + 1
            lo += 1
            if (lo > MASK_63 || lo < 0) {
                lo = lo and MASK_63
                hi += 1
            }
            table[2 * (k - K_MIN)] = hi
            table[2 * (k - K_MIN) + 1] = lo
        }
        return table
    }

    private fun timesTen(a: IntArray): IntArray {
        val result = IntArray(a.size + 1)
        var carry = 0L
        for (i in a.indices) {
            val v = (a[i].toLong() and 0xFFFFFFFFL) * 10 + carry
            result[i] = v.toInt()
            carry = v ushr 32
        }
        result[a.size] = carry.toInt()
        return trim(result)
    }

    private fun trim(a: IntArray): IntArray {
        var n = a.size
        while (n > 1 && a[n - 1] == 0) n--
        return if (n == a.size) a else a.copyOf(n)
    }

    private fun bitLength(a: IntArray): Int = 32 * (a.size - 1) + (32 - a[a.size - 1].countLeadingZeroBits())

    private fun testBit(a: IntArray, bit: Int): Boolean = (a[bit / 32] ushr (bit % 32)) and 1 != 0

    private fun shiftLeft(a: IntArray, n: Int): IntArray {
        val words = n / 32
        val bits = n % 32
        val result = IntArray(a.size + words + 1)
        for (i in a.indices) {
            val v = a[i].toLong() and 0xFFFFFFFFL
            val shifted = v shl bits
            result[i + words] = result[i + words] or shifted.toInt()
            result[i + words + 1] = result[i + words + 1] or (shifted ushr 32).toInt()
        }
        return trim(result)
    }

    private fun compare(a: IntArray, b: IntArray): Int {
        if (a.size != b.size) return a.size.compareTo(b.size)
        for (i in a.indices.reversed()) {
            val x = a[i].toLong() and 0xFFFFFFFFL
            val y = b[i].toLong() and 0xFFFFFFFFL
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    /** a - b, a ≥ b. */
    private fun subtract(a: IntArray, b: IntArray): IntArray {
        val result = IntArray(a.size)
        var borrow = 0L
        for (i in a.indices) {
            var v = (a[i].toLong() and 0xFFFFFFFFL) - borrow - (if (i < b.size) b[i].toLong() and 0xFFFFFFFFL else 0L)
            borrow = 0L
            if (v < 0) {
                v += 1L shl 32
                borrow = 1L
            }
            result[i] = v.toInt()
        }
        return trim(result)
    }
}
