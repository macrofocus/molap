/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 *
 * eiselLemire is ported from Go's strconv, Copyright 2020 The Go Authors (BSD licence):
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.convert

import kotlin.math.ulp
import org.molap.dataframe.highBits
import org.molap.dataframe.longsAreObjects
import org.molap.dataframe.lowBits

/**
 * Numbers parsed from a range of characters, as String.toInt and String.toDouble give them (correctly rounded on
 * every platform), without a String for each: for the readers (CSV) and for parse.
 *
 * @author Luc Girardin
 */
object NumberText {
    /** What [parseInt] gives for a text that is not an integer of an Int. */
    const val NOT_AN_INT: Long = Long.MIN_VALUE

    /**
     * The integer of the text from [start] until [end] (not blank), as String.toInt (ASCII digits parsed here, others by
     * it), [NOT_AN_INT] if none or out of range.
     */
    fun parseInt(s: CharArray, start: Int, end: Int): Long {
        if (!longsAreObjects) return parseIntWithLongs(s, start, end)
        var i = start
        var negative = false
        if (s[i] == '-' || s[i] == '+') {
            negative = s[i] == '-'
            i++
            if (i == end) return NOT_AN_INT
        }
        if (end - i > 10) return s.concatToString(start, end).toIntOrNull()?.toLong() ?: NOT_AN_INT
        // at most 10 digits: exact in a double (a Long is an object in Kotlin/JS, slow to compute with)
        var value = 0.0
        while (i < end) {
            val d = s[i] - '0'
            if (d < 0 || d > 9) return s.concatToString(start, end).toIntOrNull()?.toLong() ?: NOT_AN_INT
            value = value * 10 + d
            i++
        }
        if (negative) value = -value
        return if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) NOT_AN_INT else value.toInt().toLong()
    }

    /** What [parseLong] gives for a text that is not an integer of a Long, and for Long.MIN_VALUE: [isLong] tells them apart. */
    const val NOT_A_LONG: Long = Long.MIN_VALUE

    /**
     * The integer of the text from [start] until [end] (not blank), as String.toLong (ASCII digits parsed here, others by
     * it), [NOT_A_LONG] if none or out of range.
     */
    fun parseLong(s: CharArray, start: Int, end: Int): Long {
        val from = if (s[start] == '-' || s[start] == '+') start + 1 else start
        val negative = s[start] == '-'
        // at most 15 digits exact in a double, where a Long is an object (Kotlin/JS); 18 in a Long
        if (from == end || end - from > (if (longsAreObjects) 15 else 18) || digitsEnd(s, from, end) != end) {
            return s.concatToString(start, end).toLongOrNull() ?: NOT_A_LONG
        }
        if (longsAreObjects) {
            var value = 0.0
            for (i in from until end) value = value * 10 + (s[i] - '0')
            return (if (negative) -value else value).toLong()
        }
        val value = digitsValue(s, from, end, 0L)
        return if (negative) -value else value
    }

    /** Whether [value], what [parseLong] gave for the text from [start] until [end], is its integer: not [NOT_A_LONG], or the text that of Long.MIN_VALUE. */
    fun isLong(value: Long, s: CharArray, start: Int, end: Int): Boolean =
        value != NOT_A_LONG || (s[start] == '-' && s.concatToString(start, end).toLongOrNull() != null)

    /**
     * The number of the text from [start] until [end] (not blank), as String.toDouble, NaN if none: the plain decimals of
     * at most 2^53 as a mantissa and 22 as a power of ten parsed here exactly (Clinger's fast path: one correctly rounded
     * division or product), the others by String.toDouble.
     */
    fun parseDouble(s: CharArray, start: Int, end: Int): Double {
        if (!longsAreObjects) {
            val v = parseDoubleWithLongs(s, start, end)
            if (!v.isNaN()) return v
        }
        var i = start
        var negative = false
        if (s[i] == '-' || s[i] == '+') { negative = s[i] == '-'; i++ }
        // the mantissa as high * 10^lowDigits + low: its first 9 significant digits and the others, each exact in a
        // double (a Long is an object in Kotlin/JS, slow to compute with)
        var high = 0.0
        var low = 0.0
        var lowDigits = 0
        var digits = 0
        var scale = 0
        var exact = true
        var anyDigit = false
        while (i < end) {
            val d = s[i] - '0'
            if (d < 0 || d > 9) break
            if (digits < 9) {
                high = high * 10 + d
                if (high != 0.0) digits++
            } else {
                low = low * 10 + d
                lowDigits++
                digits++
            }
            anyDigit = true
            i++
        }
        if (i < end && s[i] == '.') {
            i++
            while (i < end) {
                val d = s[i] - '0'
                if (d < 0 || d > 9) break
                if (digits < 9) {
                    high = high * 10 + d
                    if (high != 0.0) digits++
                } else {
                    low = low * 10 + d
                    lowDigits++
                    digits++
                }
                anyDigit = true
                scale++
                i++
            }
        }
        var exponent = 0
        if (i < end && (s[i] == 'e' || s[i] == 'E')) {
            i++
            var expNegative = false
            if (i < end && (s[i] == '-' || s[i] == '+')) { expNegative = s[i] == '-'; i++ }
            val expStart = i
            while (i < end && s[i] in '0'..'9' && i - expStart < 6) { exponent = exponent * 10 + (s[i] - '0'); i++ }
            if (i == expStart) exact = false
            if (expNegative) exponent = -exponent
        }
        val power = exponent - scale
        if (exact && anyDigit && i == end && digits <= 18 && power >= -22 && power <= 22) {
            // the mantissa (below 10^18) as the nearest double and the rest, exactly: high * 10^lowDigits is exact (at
            // most 30 + 21 significant bits), its sum with low correctly rounded, the rest by Fast2Sum
            val scaled = if (lowDigits == 0) high else high * POWERS_OF_TEN[lowDigits]
            val mh = scaled + low
            val ml = low - (mh - scaled)
            val v = if (mh < TWO_TO_53 || (mh == TWO_TO_53 && ml <= 0.0)) {
                // at most 2^53, a double exactly: one correctly rounded division or product
                if (power < 0) mh / POWERS_OF_TEN[-power] else mh * POWERS_OF_TEN[power]
            } else {
                scaleExactly(mh, ml, power)
            }
            if (!v.isNaN()) return if (negative) -v else v
        }
        // a plain decimal (digits, a point, an exponent) parsed by the platform's correctly rounded parser
        if (exact && anyDigit && i == end) return parsePlainDecimal(s.concatToString(start, end))
        return try { s.concatToString(start, end).toDouble() } catch (e: NumberFormatException) { Double.NaN }
    }
}

/** [NumberText.parseInt] where a Long is not an object: the digits accumulated in a Long. */
private fun parseIntWithLongs(s: CharArray, start: Int, end: Int): Long {
    var i = start
    var negative = false
    if (s[i] == '-' || s[i] == '+') {
        negative = s[i] == '-'
        i++
        if (i == end) return NumberText.NOT_AN_INT
    }
    if (end - i > 10) return s.concatToString(start, end).toIntOrNull()?.toLong() ?: NumberText.NOT_AN_INT
    var value = 0L
    while (i < end) {
        val d = s[i] - '0'
        // not a digit (below '0' too, as an unsigned comparison): by String.toInt
        if ((d xor Int.MIN_VALUE) > (9 xor Int.MIN_VALUE)) return s.concatToString(start, end).toIntOrNull()?.toLong() ?: NumberText.NOT_AN_INT
        value = value * 10 + d
        i++
    }
    if (negative) value = -value
    return if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) NumberText.NOT_AN_INT else value
}

/**
 * [NumberText.parseDouble] where a Long is not an object, NaN if not parsed here (then by the path of doubles): a plain
 * decimal of at most 19 significant digits, its mantissa in a Long, by Clinger's fast path (a mantissa of at most 2^53,
 * a power of ten from -22 to 22) or else by the Eisel-Lemire algorithm (the mantissa times a power of ten of 128 bits,
 * a power from [MIN_POWER] to [MAX_POWER]), which gives up in the rare cases it cannot round for sure.
 */
private fun parseDoubleWithLongs(s: CharArray, start: Int, end: Int): Double {
    var i = start
    var negative = false
    if (s[i] == '-' || s[i] == '+') { negative = s[i] == '-'; i++ }
    // the leading zeros, not significant
    var anyDigit = false
    while (i < end && s[i] == '0') { i++; anyDigit = true }
    var w = 0L
    var digits = 0
    var scale = 0
    var from = i
    i = digitsEnd(s, i, end)
    if (i > from) {
        anyDigit = true
        digits = i - from
        if (digits > 19) return Double.NaN
        w = digitsValue(s, from, i, 0L)
    }
    if (i < end && s[i] == '.') {
        i++
        // the zeros after the point not significant either before the first other digit
        if (digits == 0) while (i < end && s[i] == '0') { i++; scale++; anyDigit = true }
        from = i
        i = digitsEnd(s, i, end)
        if (i > from) {
            anyDigit = true
            digits += i - from
            if (digits > 19) return Double.NaN
            scale += i - from
            w = digitsValue(s, from, i, w)
        }
    }
    if (!anyDigit) return Double.NaN
    var exponent = 0
    if (i < end && (s[i] == 'e' || s[i] == 'E')) {
        i++
        var expNegative = false
        if (i < end && (s[i] == '-' || s[i] == '+')) { expNegative = s[i] == '-'; i++ }
        val expStart = i
        while (i < end && s[i] in '0'..'9' && i - expStart < 6) { exponent = exponent * 10 + (s[i] - '0'); i++ }
        if (i == expStart) return Double.NaN
        if (expNegative) exponent = -exponent
    }
    if (i != end) return Double.NaN
    val power = exponent - scale
    val v = when {
        w == 0L -> 0.0
        (w ushr 53) == 0L && power >= -22 && power <= 22 -> if (power < 0) w.toDouble() / POWERS_OF_TEN[-power] else w.toDouble() * POWERS_OF_TEN[power]
        power >= MIN_POWER && power <= MAX_POWER -> eiselLemire(w, power)
        else -> Double.NaN
    }
    return if (negative) -v else v
}

/** The end of the ASCII digits from [from] (until [end] at most). */
private fun digitsEnd(s: CharArray, from: Int, end: Int): Int {
    var i = from
    while (i < end) {
        val d = s[i] - '0'
        if ((d xor Int.MIN_VALUE) > (9 xor Int.MIN_VALUE)) break
        i++
    }
    return i
}

/**
 * [w] followed by the digits from [from] until [to] (at most 19 in all): eight at a time as a tree of products, each
 * eight then one product and sum with what comes before, not one per digit (each waiting for the one before).
 */
private fun digitsValue(s: CharArray, from: Int, to: Int, w: Long): Long {
    var v = w
    var i = from
    while (i + 8 <= to) {
        val a = (s[i] - '0') * 10 + (s[i + 1] - '0')
        val b = (s[i + 2] - '0') * 10 + (s[i + 3] - '0')
        val c = (s[i + 4] - '0') * 10 + (s[i + 5] - '0')
        val d = (s[i + 6] - '0') * 10 + (s[i + 7] - '0')
        v = v * 100_000_000L + ((a * 100 + b) * 10_000 + (c * 100 + d))
        i += 8
    }
    while (i < to) { v = v * 10 + (s[i] - '0'); i++ }
    return v
}

private const val MIN_POWER = -40
private const val MAX_POWER = 40

/**
 * The double nearest to the unsigned [mantissa] (not 0) times 10^[power] (from [MIN_POWER] to [MAX_POWER]), NaN where
 * the 128 bits of the power do not tell how to round (about one decimal in 2^64), or out of the normal doubles: the
 * Eisel-Lemire algorithm (Lemire, "Number parsing at a gigabyte per second", 2021), ported from eiselLemire64 of Go's strconv.
 */
private fun eiselLemire(mantissa: Long, power: Int): Double {
    val clz = mantissa.countLeadingZeroBits()
    val man = mantissa shl clz
    var exp2 = ((217706 * power) shr 16) + 64 + 1023 - clz
    val index = power - MIN_POWER
    val ph = POWERS_HIGH[index]
    var xHi = unsignedMultiplyHigh(man, ph)
    var xLo = man * ph
    if ((xHi and 0x1FF) == 0x1FFL && unsignedLess(xLo + man, man)) {
        // the low 64 bits of the power too
        val pl = POWERS_LOW[index]
        val yHi = unsignedMultiplyHigh(man, pl)
        val yLo = man * pl
        var mergedHi = xHi
        val mergedLo = xLo + yHi
        if (unsignedLess(mergedLo, xLo)) mergedHi++
        if ((mergedHi and 0x1FF) == 0x1FFL && mergedLo + 1 == 0L && unsignedLess(yLo + man, man)) return Double.NaN
        xHi = mergedHi
        xLo = mergedLo
    }
    val msb = (xHi ushr 63).toInt()
    var m = xHi ushr (msb + 9)
    exp2 -= 1 xor msb
    // halfway between two doubles, or not quite: not here
    if (xLo == 0L && (xHi and 0x1FF) == 0L && (m and 3) == 1L) return Double.NaN
    m += m and 1
    m = m ushr 1
    if ((m ushr 53) != 0L) { m = m ushr 1; exp2++ }
    if (exp2 <= 0 || exp2 >= 0x7FF) return Double.NaN
    return Double.fromBits((exp2.toLong() shl 52) or (m and 0x000FFFFFFFFFFFFFL))
}

private fun unsignedLess(a: Long, b: Long): Boolean = (a xor Long.MIN_VALUE) < (b xor Long.MIN_VALUE)

/** The high 64 bits of the product of [a] and [b], both unsigned. */
internal fun unsignedMultiplyHigh(a: Long, b: Long): Long {
    val aLo = a and 0xFFFFFFFFL
    val aHi = a ushr 32
    val bLo = b and 0xFFFFFFFFL
    val bHi = b ushr 32
    val ll = aLo * bLo
    val lh = aLo * bHi
    val hl = aHi * bLo
    val mid = (ll ushr 32) + (lh and 0xFFFFFFFFL) + (hl and 0xFFFFFFFFL)
    return aHi * bHi + (lh ushr 32) + (hl ushr 32) + (mid ushr 32)
}

/** The powers of ten from 10^[MIN_POWER] to 10^[MAX_POWER] in 128 bits, normalised (the highest bit set) and truncated: their high 64 bits. */
private val POWERS_HIGH = longArrayOf(
    -8403381297090862394L, -5892540602936190089L, -2753989735242849707L, -8638772612167862923L,
    -6186779746782440750L, -3121788665050663033L, -8868646943297746252L, -6474122660694794911L,
    -3480967307441105734L, -9093133594791772940L, -6754730975062328271L, -3831727700400522434L,
    -177973607073265139L, -7028762532061872568L, -4174267146649952806L, -606147914885053103L,
    -7296371474444240046L, -4508778324627912153L, -1024286887357502287L, -7557708332239520786L,
    -4835449396872013078L, -1432625727662628443L, -7812920107430224633L, -5154464115860392887L,
    -1831394126398103205L, -8062150356639896359L, -5466001927372482545L, -2220816390788215277L,
    -8305539271883716405L, -5770238071427257602L, -2601111570856684098L, -8543223759426509417L,
    -6067343680855748868L, -2972493582642298180L, -8775337516792518219L, -6357485877563259869L,
    -3335171328526686933L, -9002011107970261189L, -6640827866535438582L, -3689348814741910324L,
    Long.MIN_VALUE, -6917529027641081856L, -4035225266123964416L, -432345564227567616L,
    -7187745005283311616L, -4372995238176751616L, -854558029293551616L, -7451627795949551616L,
    -4702848726509551616L, -1266874889709551616L, -7709325833709551616L, -5024971273709551616L,
    -1669528073709551616L, -7960984073709551616L, -5339544073709551616L, -2062744073709551616L,
    -8206744073709551616L, -5646744073709551616L, -2446744073709551616L, -8446744073709551616L,
    -5946744073709551616L, -2821744073709551616L, -8681119073709551616L, -6239712823709551616L,
    -3187955011209551616L, -8910000909647051616L, -6525815118631426616L, -3545582879861895366L,
    -9133518327554766460L, -6805211891016070171L, -3894828845342699810L, -256850038250986858L,
    -7078060301547948643L, -4235889358507547899L, -683175679707046970L, -7344513827457986212L,
    -4568956265895094861L, -1099509313941480672L, -7604722348854507276L, -4894216917640746191L,
    -1506085128623544835L,
)

/** The low 64 bits of the powers of [POWERS_HIGH]. */
private val POWERS_LOW = longArrayOf(
    2532056854628769813L, -6058300968568813542L, -7572876210711016927L, 9102010423587778132L,
    -2457545025797441047L, -7683617300674189212L, -4802260812921368258L, -1391139997724322418L,
    7484447039699372786L, -9157278655470055721L, -6834912300910181747L, 679731660717048624L,
    -8373707460958465028L, 8601490892183123069L, -7694880458480647779L, 4216457482181353988L,
    -4282243101277735614L, 8482254178684994195L, 5991131704928854840L, -3173071712060547581L,
    -8578025658503072380L, 3112525982153323237L, 4251171748059520975L, 702278666647013314L,
    5489534351736154547L, 1125115960621402640L, 6018080969204141204L, 2910915193077788601L,
    -486521013540076077L, -608151266925095096L, -5371875102083756773L, 3560107088838733872L,
    -161552157378970563L, 4409745821703674700L, -6467280898289979121L, 1139270913992301907L,
    -3187597375937010520L, 7231123676894144233L, 4427218577690292387L, -3689348814741910324L,
    0L, 0L, 0L, 0L,
    0L, 0L, 0L, 0L,
    0L, 0L, 0L, 0L,
    0L, 0L, 0L, 0L,
    0L, 0L, 0L, 0L,
    0L, 0L, 0L, 0L,
    0L, 0L, 0L, 0L,
    4611686018427387904L, 5764607523034234880L, -6629298651489370112L, 5548434740920451072L,
    -1143914305352105984L, 7793479155164643328L, -4093209111326359552L, 4359273333062107136L,
    5449091666327633920L, 2199678564482154496L, 1374799102801346560L, 1718498878501683200L,
    6759809616554491904L,
)

private const val TWO_TO_53 = 9007199254740992.0

private val POWERS_OF_TEN = DoubleArray(23) { var p = 1.0; repeat(it) { p *= 10.0 }; p }

/**
 * The double nearest to a plain decimal ([-+]digits[.digits][e[-+]digits], already checked): String.toDouble on the
 * JVM, JavaScript's parseFloat on JS and Wasm (Kotlin/Wasm's String.toDouble is not always correctly rounded).
 */
internal expect fun parsePlainDecimal(text: String): Double

private const val SPLITTER = 134217729.0 // 2^27 + 1

/** a * b as the sum of two doubles, exactly (Dekker's product, no fused multiply-add needed). */
private inline fun twoProduct(a: Double, b: Double, result: (high: Double, low: Double) -> Double): Double {
    val p = a * b
    val ca = SPLITTER * a
    val ah = ca - (ca - a)
    val al = a - ah
    val cb = SPLITTER * b
    val bh = cb - (cb - b)
    val bl = b - bh
    return result(p, ((ah * bh - p) + ah * bl + al * bh) + al * bl)
}

/**
 * The double nearest to a mantissa (above 2^53, below 10^18; the sum of [mh], the double nearest to it, and [ml]) times 10^[power] (from -22 to 22), NaN if it cannot tell
 * for sure: the value computed as a sum of two doubles (about 104 bits, an error far below 2^-90 of the value), whose
 * first is the nearest double unless the value lies within that error of the middle between two doubles (about one
 * decimal in 2^37), when String.toDouble decides.
 */
private fun scaleExactly(mh: Double, ml: Double, power: Int): Double {
    val p = POWERS_OF_TEN[if (power < 0) -power else power]
    var high: Double
    var low: Double
    if (power >= 0) {
        // mh * p exactly, plus ml * p
        high = 0.0
        low = twoProduct(mh, p) { h, l -> high = h; l } + ml * p
    } else {
        // q = mh / p, then the remainder (mh + ml) - q * p (mh - q * p exact by Sterbenz) divided by p
        val q = mh / p
        var th = 0.0
        val tl = twoProduct(q, p) { h, l -> th = h; l }
        high = q
        low = (((mh - th) - tl) + ml) / p
    }
    // normalised: the first the nearest double to the sum, the second what is left (two-sum)
    val sum = high + low
    val bv = sum - high
    val rest = (high - (sum - bv)) + (low - bv)
    if (sum.isInfinite() || sum == 0.0) return Double.NaN
    // a power of two: the double below is nearer, the middle below not where it is for the others
    if (lowBits(sum) == 0 && (highBits(sum) and 0xFFFFF) == 0) return Double.NaN
    val half = sum.ulp / 2
    val margin = kotlin.math.abs(sum) * 1e-27 // about 2^-90
    return if (kotlin.math.abs(kotlin.math.abs(rest) - half) <= margin) Double.NaN else sum
}
