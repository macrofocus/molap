/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.collection.UniversalComparator
import kotlin.math.sign
import kotlin.reflect.KClass

/**
 * The order in which a range of a column of no one type is taken ([OrdinalDimension.filterRange]), of numbers and texts, say:
 * that of [UniversalComparator], the numbers first and the texts after them, but the numbers as Doubles, as in a column of
 * numbers (0 and -0 are the same). Values that compare as equal are always in a range together. A list, a map or an array
 * is taken by its text, after the texts ([placeOf]).
 *
 * @author Luc Girardin
 */
object RangeOrder : Comparator<Any> {
    private val universal = UniversalComparator()

    override fun compare(a: Any, b: Any): Int = when {
        a is String && b is String -> a.compareTo(b)
        a is Number && b is Number -> {
            val x = a.toDouble()
            val y = b.toDouble()
            // compareTo for a NaN, above every number, but not for the zeros
            if (x < y) -1 else if (x > y) 1 else if (x == y) 0 else x.compareTo(y)
        }
        a is JustAbove || b is JustAbove -> justAbove(compare(valueOf(a), valueOf(b)), a, b)
        else -> universal.compare(a, b)
    }

    /**
     * The order of two values in a column of one type: that of the numbers, or their natural one; null if they have none
     * between them, as a number and a text (the limit of a range over a column that has become one of numbers).
     */
    internal fun natural(a: Any, b: Any): Int? = when {
        a is String && b is String -> a.compareTo(b)
        a is Number && b is Number -> compare(a, b)
        a is JustAbove || b is JustAbove -> natural(valueOf(a), valueOf(b))?.let { justAbove(it, a, b) }
        a is ListText && b is ListText -> compare(a, b)
        a !is Comparable<*> || b !is Comparable<*> -> null
        // The basic types compare with their own only, and JavaScript does not say so
        a::class != b::class && (isBasic(a) || isBasic(b)) -> null
        else -> try {
            @Suppress("UNCHECKED_CAST")
            (a as Comparable<Any>).compareTo(b)
        } catch (e: Exception) {
            // Of other classes, or amounts of two currencies
            null
        }
    }

    /**
     * What a [value] of a column is taken by, in this order, on an axis or in a range: itself if it has an order; a list, a
     * map, an array or a JSON object by the text that shows it, the same for two of them that read the same. Null if it has
     * no place: null, a NaN, bytes, a value of another class without an order, and a list of more than 30
     * elements, at any depth, which is a vector or a time series.
     */
    fun placeOf(value: Any?): Any? = when (value) {
        null, is String -> value
        is Number -> if (value.toDouble().isNaN()) null else value
        is Comparable<*> -> value
        else -> ListText.of(value)
    }

    /** A value of the column at the [place], that which [placeOf] was given: two lists of the same text have the same one. */
    fun valueAt(place: Any): Any = (place as? ListText)?.value ?: place

    /** The text that shows a [value] or its place: an array, also one within a list, by its elements, the first 100 of a long one. */
    fun textOf(value: Any): String = if (value is ByteArray) value.toString() else ListText.text(value)

    /** The [limit] of a range as the values of the column are taken ([placeOf]): one without a place as it is. */
    internal fun limitOf(limit: Any): Any = if (limit is JustAbove) JustAbove(limitOf(limit.value)) else placeOf(limit) ?: limit

    /** Whether a column of the [type] is of no one type, so that its values may be of any class. */
    internal fun isOpen(type: KClass<*>): Boolean = type == Any::class || type == Comparable::class

    private fun isBasic(value: Any): Boolean = value is Number || value is String || value is Boolean || value is Char

    /**
     * A limit just above the [value], with no other value between them: the range from it down to the value itself is that
     * of all the others ([OrdinalDimension.filterOut]), where that from a value to itself is of this value alone.
     */
    internal class JustAbove(val value: Any) {
        override fun equals(other: Any?): Boolean = other is JustAbove && value == other.value
        override fun hashCode(): Int = value.hashCode()
        override fun toString(): String = "just above $value"
    }

    private fun valueOf(limit: Any): Any = (limit as? JustAbove)?.value ?: limit

    /** The order of [a] and [b], one of them just above its value, from that of the [values]. */
    private fun justAbove(values: Int, a: Any, b: Any): Int = if (values != 0) values.sign else (a is JustAbove).compareTo(b is JustAbove)
}
