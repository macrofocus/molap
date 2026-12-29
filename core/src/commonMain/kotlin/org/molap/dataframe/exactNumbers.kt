/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.subset.RangeOrder
import kotlin.math.floor
import kotlin.reflect.KClass

/** The [value], a whole number as a Long and another one as a Double, so that numbers of the same value are equal. */
internal fun exactly(value: Any?): Any? = when (value) {
    is Long -> value
    // before the whole numbers: in JavaScript any number but a Long is an Int, 2.5 too
    is Double, is Float -> (value as Number).toDouble().let { if (isWhole(it)) it.toLong() else it }
    is Int, is Short, is Byte -> (value as Number).toLong()
    else -> value
}

/** 2 to the power of 63: every whole Double from the negative of it to below it is that of a Long. */
private const val LONGS = 9223372036854775808.0

/** Whether the [value] is that of a Long. */
private fun isWhole(value: Double): Boolean = value == floor(value) && value >= -LONGS && value < LONGS

/**
 * Whether keys of a column of the class [left] and one of the class [right] are to be compared by [exactly]: both can
 * hold numbers, of different classes. Those of one class are equal as they are.
 */
internal fun areOfSeveralNumbers(left: KClass<*>, right: KClass<*>): Boolean {
    fun isOpen(type: KClass<*>) = type == Number::class || RangeOrder.isOpen(type)
    return (left != right || isOpen(left)) && (left in ColumnSlice.NUMERIC || isOpen(left)) && (right in ColumnSlice.NUMERIC || isOpen(right))
}

/**
 * The class of a column of keys of both classes [left] and [right] of numbers, which holds each of them exactly: Long for
 * Int and Long, Double for Int and Double, Number (the numbers as they are) for Long and Double, as a Double does not
 * keep all the digits of a Long. Null if they are the same, or not both of numbers.
 */
internal fun exactClass(left: KClass<*>, right: KClass<*>): KClass<*>? {
    if (left == right || left !in ColumnSlice.NUMERIC || right !in ColumnSlice.NUMERIC) return null
    val both = setOf(left, right)
    val decimals = Double::class in both || Float::class in both
    return when {
        Number::class in both || (Long::class in both && decimals) -> Number::class
        decimals -> Double::class
        Long::class in both -> Long::class
        else -> Int::class
    }
}

/** The number [value] as one of the class [type] that [exactClass] gave. */
internal fun ofExactClass(value: Any?, type: KClass<*>): Any? = when {
    value !is Number -> value
    type == Long::class -> value.toLong()
    type == Double::class -> value.toDouble()
    type == Int::class -> value.toInt()
    else -> value
}

/**
 * The values of the [column] to match with integers, unboxed: those that are whole numbers of a Long, and whether each is
 * not one (a null, a decimal, another value), so equal to none of them.
 */
internal fun <C> DataFrame<*, C, *>.wholeKeys(column: C): Pair<LongArray, BooleanArray?> {
    val slice = columnSlice(column)
    val doubles = slice?.column as? DoubleColumn
    val values = if (doubles == null) readValues(column) else null
    val n = values?.size ?: slice!!.size
    val longs = LongArray(n)
    val others = BooleanArray(n)
    val any = overBlocks(n, joinChunks(n)) { _, from, to ->
        var some = false
        for (i in from until to) {
            if (doubles != null) {
                val a = slice.address(i)
                val v = if (a < 0 || doubles.isNull(a)) Double.NaN else doubles.values[a]
                if (isWhole(v)) longs[i] = v.toLong() else { others[i] = true; some = true }
            } else {
                val v = exactly(values!![i])
                if (v is Long) longs[i] = v else { others[i] = true; some = true }
            }
        }
        some
    }.any { it }
    return longs to if (any) others else null
}
