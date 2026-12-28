/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from prefuse, Copyright (c) 2004-2011 Regents of the University of California (BSD licence), and modified:
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.expression

import org.molap.expression.ExpressionFunction.Companion.VARARGS
import kotlin.math.E
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.random.Random

internal fun FunctionTable.registerBuiltInFunctions() {
    // tuple functions
    addFunction("ROW") { IntFunction("ROW", 0) { it.row } }

    // numeric functions
    fun unary(name: String, f: (Double) -> Double) = DoubleFunction(name, 1) { f(param(0).getDouble(it)) }
    addFunction("ABS") { unary("ABS", ::abs) }
    addFunction("ACOS") { unary("ACOS", ::acos) }
    addFunction("ASIN") { unary("ASIN", ::asin) }
    addFunction("ATAN") { unary("ATAN", ::atan) }
    addFunction("ATAN2") { DoubleFunction("ATAN2", 2) { atan2(param(0).getDouble(it), param(1).getDouble(it)) } }
    addFunction("CEIL") { unary("CEIL", ::ceil) }
    addFunction("CEILING") { unary("CEIL", ::ceil) }
    addFunction("COS") { unary("COS", ::cos) }
    addFunction("COT") { unary("COT") { 1 / tan(it) } }
    addFunction("DEGREES") { unary("DEGREES") { it * (180.0 / PI) } }
    addFunction("E") { DoubleFunction("E", 0) { E } }
    addFunction("EXP") { unary("EXP", ::exp) }
    addFunction("FLOOR") { unary("FLOOR", ::floor) }
    addFunction("LOG") {
        DoubleFunction("LOG", 2, 1) {
            if (paramCount == 2) ln(param(1).getDouble(it)) / ln(param(0).getDouble(it))
            else ln(param(0).getDouble(it))
        }
    }
    addFunction("LOG2") { unary("LOG2", MathLib::log2) }
    addFunction("LOG10") { unary("LOG10", MathLib::log10) }
    addFunction("MAX") { DoubleFunction("MAX", VARARGS, 1) { t -> parameters.maxOf { it.getDouble(t) } } }
    addFunction("MIN") { DoubleFunction("MIN", VARARGS, 1) { t -> parameters.minOf { it.getDouble(t) } } }
    addFunction("MOD") { DoubleFunction("MOD", 2) { param(0).getDouble(it) % param(1).getDouble(it) } }
    addFunction("PI") { DoubleFunction("PI", 0) { PI } }
    addFunction("POW") { DoubleFunction("POW", 2) { param(0).getDouble(it).pow(param(1).getDouble(it)) } }
    addFunction("POWER") { DoubleFunction("POW", 2) { param(0).getDouble(it).pow(param(1).getDouble(it)) } }
    addFunction("RADIANS") { unary("RADIANS") { it * (PI / 180.0) } }
    addFunction("RAND") { DoubleFunction("RAND", 0) { Random.nextDouble() } }
    addFunction("ROUND") { unary("ROUND", MathLib::roundHalfUp) }
    // ROUND(x [, digits]) of SQL, which SqlTranslator writes as this: halves away from zero (-2.5 to -3, where ROUND
    // gives -2)
    addFunction("ROUND_HALF_AWAY") {
        DoubleFunction("ROUND_HALF_AWAY", 2, 1) {
            val x = param(0).getDouble(it)
            if (paramCount == 2) MathLib.roundHalfAway(x, param(1).getDouble(it)) else MathLib.roundHalfAway(x)
        }
    }
    addFunction("SIGN") {
        IntFunction("SIGN", 1) {
            val d = param(0).getDouble(it)
            if (d < 0) -1 else if (d == 0.0) 0 else 1
        }
    }
    // Whether a number is NaN: the comparisons order it above every number (as Double.compareTo), so none rules it out. A
    // text is none, in a column of numbers and texts
    addFunction("ISNAN") { BooleanFunction("ISNAN", 1) { isNaN(it) } }
    addFunction("SIN") { unary("SIN", ::sin) }
    addFunction("SQRT") { unary("SQRT", ::sqrt) }
    addFunction("SUM") { DoubleFunction("SUM", VARARGS, 1) { t -> parameters.sumOf { it.getDouble(t) } } }
    addFunction("TAN") { unary("TAN", ::tan) }
    addFunction("SAFELOG10") { unary("SAFELOG10", MathLib::safeLog10) }
    addFunction("SAFESQRT") { unary("SAFESQRT", MathLib::safeSqrt) }

    // string functions
    addFunction("CAP") { StringFunction("CAP", 1) { StringLib.capitalizeFirstOnly(string(0, it)) } }
    addFunction("CONCAT") {
        StringFunction("CONCAT", VARARGS) { t -> parameters.joinToString("") { valueOrNull(it, t)?.toString() ?: "" } }
    }
    addFunction("CONCAT_WS") {
        StringFunction("CONCAT_WS", VARARGS, 1) { t ->
            parameters.drop(1).joinToString(string(0, t)) { valueOrNull(it, t)?.toString() ?: "" }
        }
    }
    addFunction("FORMAT") { StringFunction("FORMAT", 2) { StringLib.formatFixed(param(0).getDouble(it), param(1).getInt(it)) } }
    addFunction("INSERT") {
        StringFunction("INSERT", 4) {
            val str = string(0, it)
            val pos = param(1).getInt(it)
            val len = param(2).getInt(it)
            val newstr = string(3, it)
            val end = pos + len
            when {
                pos < 0 || pos > str.length -> str
                len < 0 || end > str.length -> str.substring(0, pos) + newstr
                else -> str.substring(0, pos) + newstr + str.substring(end)
            }
        }
    }
    addFunction("LENGTH") { IntFunction("LENGTH", 1) { string(0, it).length } }
    addFunction("LOWER") { StringFunction("LOWER", 1) { string(0, it).lowercase() } }
    addFunction("LCASE") { StringFunction("LOWER", 1) { string(0, it).lowercase() } }
    addFunction("LEFT") { StringFunction("LEFT", 2) { string(0, it).take(param(1).getInt(it).coerceAtLeast(0)) } }
    addFunction("LPAD") { StringFunction("LPAD", 3) { StringLib.pad(string(0, it), param(1).getInt(it), string(2, it), left = true) } }
    addFunction("MID") { substringFunction("SUBSTRING") }
    addFunction("POSITION") { IntFunction("POSITION", 2) { string(1, it).indexOf(string(0, it)) } }
    addFunction("REVERSE") { StringFunction("REVERSE", 1) { string(0, it).reversed() } }
    addFunction("REPEAT") { StringFunction("REPEAT", 2) { string(0, it).repeat(param(1).getInt(it).coerceAtLeast(0)) } }
    // the text itself, not a pattern (REGEXP_REPLACE is for those); nothing to replace when it is empty, as in SQL
    addFunction("REPLACE") {
        StringFunction("REPLACE", 3) {
            val text = string(0, it)
            val old = string(1, it)
            val new = string(2, it)
            if (old.isEmpty()) text else text.replace(old, new)
        }
    }
    addFunction("RIGHT") {
        StringFunction("RIGHT", 2) {
            string(0, it).takeLast(param(1).getInt(it).coerceAtLeast(0))
        }
    }
    addFunction("RPAD") { StringFunction("RPAD", 3) { StringLib.pad(string(0, it), param(1).getInt(it), string(2, it), left = false) } }
    addFunction("SPACE") { StringFunction("SPACE", 1) { " ".repeat(param(0).getInt(it).coerceAtLeast(0)) } }
    addFunction("SUBSTRING") { substringFunction("SUBSTRING") }
    addFunction("UPPER") { StringFunction("UPPER", 1) { string(0, it).uppercase() } }
    addFunction("UCASE") { StringFunction("UPPER", 1) { string(0, it).uppercase() } }

    // color functions
    addFunction("RGB") {
        IntFunction("RGB", 3) { ColorLib.rgb(param(0).getInt(it), param(1).getInt(it), param(2).getInt(it)) }
    }
    addFunction("RGBA") {
        IntFunction("RGBA", 4) {
            ColorLib.rgba(param(0).getInt(it), param(1).getInt(it), param(2).getInt(it), param(3).getInt(it))
        }
    }
    addFunction("GRAY") {
        IntFunction("GRAY", 2, 1) {
            val g = param(0).getInt(it)
            if (paramCount == 2) ColorLib.gray(g, param(1).getInt(it)) else ColorLib.gray(g)
        }
    }
    addFunction("HEX") { IntFunction("HEX", 1) { ColorLib.hex(string(0, it)) } }
    addFunction("HSB") {
        IntFunction("HSB", 3) { ColorLib.hsb(param(0).getFloat(it), param(1).getFloat(it), param(2).getFloat(it)) }
    }
    addFunction("HSBA") {
        IntFunction("HSBA", 4) {
            ColorLib.hsba(param(0).getFloat(it), param(1).getFloat(it), param(2).getFloat(it), param(3).getFloat(it))
        }
    }
    addFunction("COLORINTERP") {
        IntFunction("COLORINTERP", 3) { ColorLib.interp(param(0).getInt(it), param(1).getInt(it), param(2).getDouble(it)) }
    }
}

private fun substringFunction(name: String) = StringFunction(name, 3, 2) {
    val src = string(0, it)
    // clamped to the string, as spreadsheets do, rather than failing for a string shorter than asked
    val pos = param(1).getInt(it)
    val start = pos.coerceIn(0, src.length)
    if (paramCount == 3) src.substring(start, (pos.toLong() + param(2).getInt(it)).coerceIn(start.toLong(), src.length.toLong()).toInt()) else src.substring(start)
}

/**
 * The mathematical functions that the Kotlin standard library does not have as the expressions need them.
 *
 * @author Luc Girardin
 */
internal object MathLib {
    private val LOG10 = ln(10.0)
    private val LOG2 = ln(2.0)

    fun log2(x: Double): Double = ln(x) / LOG2

    fun log10(x: Double): Double = ln(x) / LOG10

    /** The integer nearest to [x], the greater of two as near (as Java's Math.round); NaN and infinities as they are. */
    fun roundHalfUp(x: Double): Double {
        val below = floor(x)
        // + 0.0: 0.0 rather than -0.0
        return (if (x - below >= 0.5) below + 1 else below) + 0.0
    }

    /** The integer nearest to [x], the farther from zero of two as near (as SQL); NaN and infinities as they are. */
    fun roundHalfAway(x: Double): Double = if (x < 0) 0.0 - roundHalfUp(-x) else roundHalfUp(x)

    /** [x] rounded to the number of [digits] after the decimal point (before it if negative), halves away from zero. */
    fun roundHalfAway(x: Double, digits: Double): Double {
        val scale = 10.0.pow(digits)
        val scaled = x * scale
        // too large a number to have such digits
        if (scaled.isInfinite()) return x
        return roundHalfAway(scaled) / scale
    }

    /** A "negative safe" logarithm base 10. */
    fun safeLog10(value: Double): Double {
        var x = value
        val neg = x < 0.0
        if (neg) x = -x
        if (x < 10.0) x += (10.0 - x) / 10
        x = ln(x) / LOG10
        return if (neg) -x else x
    }

    /** A "negative safe" square root. */
    fun safeSqrt(x: Double): Double = if (x < 0) -sqrt(-x) else sqrt(x)
}

/**
 * The text functions that the Kotlin standard library does not have as the expressions need them.
 *
 * @author Luc Girardin
 */
internal object StringLib {
    /** Capitalizes the first letter of each word, lower-casing the others. */
    fun capitalizeFirstOnly(s: String): String {
        if (s.isEmpty()) return s
        val sb = StringBuilder(s.length)
        sb.append(s[0].uppercaseChar())
        var space = s[0].isWhitespace()
        for (i in 1 until s.length) {
            var c = s[i]
            if (c.isWhitespace()) {
                space = true
            } else if (space) {
                c = c.uppercaseChar()
                space = false
            } else {
                c = c.lowercaseChar()
            }
            sb.append(c)
        }
        return sb.toString()
    }

    /** Pads (or truncates) [str] to [len] characters with repetitions of [pad], on the left or the right. */
    fun pad(str: String, len: Int, pad: String, left: Boolean): String {
        if (str.length > len) return str.substring(0, len.coerceAtLeast(0))
        if (str.length == len || pad.isEmpty()) return str
        val diff = len - str.length
        val padding = pad.repeat((diff + pad.length - 1) / pad.length).substring(0, diff)
        return if (left) padding + str else str + padding
    }

    /** Formats [x] with exactly [decimals] fraction digits (rounding half up), without grouping. */
    fun formatFixed(x: Double, decimals: Int): String {
        if (x.isNaN() || x.isInfinite()) return x.toString()
        val d = decimals.coerceIn(0, 15)
        val scale = 10.0.pow(d)
        val scaledAbs = abs(x) * scale
        if (scaledAbs >= 9.0E18) return x.toString()
        val scaled = TypeLib.round(scaledAbs)
        var factor = 1L
        repeat(d) { factor *= 10 }
        val integer = scaled / factor
        val fraction = (scaled % factor).toString().padStart(d, '0')
        val sign = if (x < 0 && scaled != 0L) "-" else ""
        return if (d == 0) "$sign$integer" else "$sign$integer.$fraction"
    }
}

/** Whether the argument of a function is NaN; fails for a null. */
internal fun FunctionExpression.isNaN(t: Tuple): Boolean {
    val value = param(0).get(t) ?: throw NullPointerException("NULL argument to $name")
    return value is Number && value.toDouble().isNaN()
}
