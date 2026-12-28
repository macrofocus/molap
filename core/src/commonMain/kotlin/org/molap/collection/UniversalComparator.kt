/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.collection

import org.molap.platform.orderingClass
import kotlin.math.abs
import kotlin.math.sign
import kotlin.reflect.KClass

/**
 * Compares any two values, in one order whatever they are: nulls first; then the numbers, by value whatever their classes, NaN
 * above the others; then the values of the other classes that have an order (booleans, dates), each class by its natural
 * order (a Timestamp with the Dates, whose order it has), the classes by their names; then the texts; then the values that
 * have no order, by their text.
 *
 * @author Luc Girardin
 */
class UniversalComparator : Comparator<Any?> {
    override fun compare(a: Any?, b: Any?): Int = when {
        a == null || b == null -> if (a != null) 1 else if (b != null) -1 else 0
        a is String && b is String -> a.compareTo(b)
        a is Number && b is Number -> compare(a, b)
        else -> {
            // Not a number with a text by their texts, the numbers by value: 9 came before 10, 10 before "5x" and "5x" before 9,
            // so that a sort gave another order when the values came in another one
            val kind = kindOf(a)
            val kinds = kind.compareTo(kindOf(b))
            when {
                kinds != 0 -> kinds
                kind == WITHOUT_ORDER -> a.toString().compareTo(b.toString())
                a::class == b::class -> natural(a, b)
                else -> compareClasses(orderingClass(a), orderingClass(b)) ?: naturalBothWays(a, b) ?: compareClasses(a::class, b::class)
                    ?: a.toString().compareTo(b.toString())
            }
        }
    }

    /** Compares two numbers of any classes by their value. */
    fun compare(number1: Number, number2: Number): Int {
        if (number1::class == number2::class && number1 is Comparable<*>) return natural(number1, number2)
        val double1 = number1.toDouble()
        val double2 = number2.toDouble()
        val doubles = double1.compareTo(double2)
        // A Long from 2^53 on, where several have the same Double, by its own value: 2^53 + 1 is above 2^53, a Double too
        return when {
            doubles != 0 || abs(double1) < 9007199254740992.0 -> doubles
            number1 is Long && (number2 is Double || number2 is Float) -> compareLong(number1, double2)
            number2 is Long && (number1 is Double || number1 is Float) -> -compareLong(number2, double1)
            else -> 0
        }
    }

    /** Compares [long] with [double], its value as a Double. */
    private fun compareLong(long: Long, double: Double): Int =
        // 2^63 is no Long, the largest one is given for it
        if (double >= 9223372036854775808.0) -1 else long.compareTo(double.toLong())

    /** Compares two values of the same class, so comparable to each other. */
    @Suppress("UNCHECKED_CAST")
    private fun natural(a: Any, b: Any): Int = (a as Comparable<Any>).compareTo(b)

    /**
     * Compares two values of two classes whose order is defined by the same one, null if they do not compare after all. Both
     * ways: a Date is equal to a Timestamp within its millisecond, but this one is above it.
     */
    private fun naturalBothWays(a: Any, b: Any): Int? = try {
        val there = natural(a, b).sign
        val back = natural(b, a).sign
        if (there == 0) -back else there.takeIf { it != back }
    } catch (e: Exception) {
        null
    }

    /** Compares two classes by their names, null if they are the same, or have the same name. */
    private fun compareClasses(a: KClass<*>, b: KClass<*>): Int? {
        if (a == b) return null
        val names = a.simpleName.orEmpty().compareTo(b.simpleName.orEmpty())
        // Two classes of one name, of different packages, which JavaScript does not tell
        return (if (names != 0) names else a.toString().compareTo(b.toString())).takeIf { it != 0 }
    }

    private fun kindOf(value: Any): Int = when (value) {
        is Number -> NUMBER
        is String -> TEXT
        is Comparable<*> -> WITH_ORDER
        else -> WITHOUT_ORDER
    }

    private companion object {
        const val NUMBER = 0
        const val WITH_ORDER = 1
        const val TEXT = 2
        const val WITHOUT_ORDER = 3
    }
}
