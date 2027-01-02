/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from prefuse, Copyright (c) 2004-2011 Regents of the University of California (BSD licence), and modified:
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.expression

import org.molap.subset.RangeOrder
import kotlin.math.floor
import kotlin.math.sign
import kotlin.reflect.KClass

/**
 * Type helpers. Kotlin has no primitive/wrapper distinction at the [KClass] level, so `Int::class` plays the role
 * of both `int.class` and `Integer.class`.
 *
 * @author Luc Girardin
 */
internal object TypeLib {
    fun isNumericType(type: KClass<*>): Boolean =
        type == Int::class || type == Long::class || type == Double::class ||
            type == Float::class || type == Short::class || type == Byte::class

    /** Numeric promotion as in prefuse: double > float > long > int (byte and short promote to int). */
    fun getNumericType(c1: KClass<*>, c2: KClass<*>): KClass<*> {
        if (!isNumericType(c1) || !isNumericType(c2)) {
            throw IllegalArgumentException("Input types must be numeric types, found ${c1.simpleName} and ${c2.simpleName}")
        }
        return when {
            c1 == Double::class || c2 == Double::class -> Double::class
            c1 == Float::class || c2 == Float::class -> Float::class
            c1 == Long::class || c2 == Long::class -> Long::class
            else -> Int::class
        }
    }

    /** The type shared by two branches: identical types, numeric promotion, or `Any::class`. */
    fun getSharedType(type1: KClass<*>, type2: KClass<*>): KClass<*> = when {
        type1 == type2 -> type1
        isNumericType(type1) && isNumericType(type2) -> getNumericType(type1, type2)
        else -> Any::class
    }

    /** Evaluates [expression] using the accessor matching the numeric [type] and returns the boxed value. */
    fun numericValue(expression: Expression, tuple: Tuple, type: KClass<*>): Any = when (type) {
        Double::class -> expression.getDouble(tuple)
        Float::class -> expression.getFloat(tuple)
        Long::class -> expression.getLong(tuple)
        Int::class, Short::class, Byte::class -> expression.getInt(tuple)
        else -> throw IllegalStateException("Not a numeric type: ${type.simpleName}")
    }

    /** Equivalent of Java's `Math.round(double)`. */
    fun round(value: Double): Long = floor(value + 0.5).toLong()

    /** The order of two doubles by their value: 0.0 and -0.0 the same, NaN above every number and equal to itself. */
    fun compareDoubles(a: Double, b: Double): Int = if (a < b) -1 else if (a > b) 1 else if (a == b) 0 else a.compareTo(b)

    /** Compares two values of [type] using the typed accessors, returning -1, 0 or 1. */
    fun compareNumeric(type: KClass<*>, left: Expression, right: Expression, tuple: Tuple): Int = when (type) {
        Double::class -> compareDoubles(left.getDouble(tuple), right.getDouble(tuple))
        Float::class -> compareDoubles(left.getFloat(tuple).toDouble(), right.getFloat(tuple).toDouble())
        Long::class -> left.getLong(tuple).compareTo(right.getLong(tuple))
        else -> left.getInt(tuple).compareTo(right.getInt(tuple))
    }.sign

    /**
     * Whether the value [a] of [left] and [b] of [right] are equal: two nulls, numbers of the same value, values of the same
     * place in their order, or equal ones if they have none. Those that do not compare, as a number and a text, are not. Dates,
     * times and texts as [compareTimes], which fails for a text that is none.
     */
    fun areEqual(left: Expression, a: Any?, right: Expression, b: Any?, schema: Schema): Boolean = when {
        a == null || b == null -> a == null && b == null
        a is String && b is String -> a == b
        a is Number && b is Number -> DefaultLiteralComparator.compare(a, b) == 0
        a !is Comparable<*> || b !is Comparable<*> -> a == b
        else -> compareTimes(left, a, right, b, schema)?.let { it == 0 } ?: when {
            isOpen(left, schema) || isOpen(right, schema) -> RangeOrder.compare(a, b) == 0
            else -> RangeOrder.natural(a, b)?.let { it == 0 } ?: (a == b)
        }
    }

    /**
     * Compares the value [a] of [left] with [b] of [right], as [DefaultLiteralComparator]; fails if they have no order
     * between them, as a column of numbers and a text, unless one is of a column of no one type, which may hold both. Dates,
     * times and texts as [compareTimes].
     */
    fun compare(left: Expression, a: Any?, right: Expression, b: Any?, schema: Schema): Int = when {
        a is String && b is String -> a.compareTo(b).sign
        a == null || b == null || (a is Number && b is Number) -> DefaultLiteralComparator.compare(a, b)
        else -> compareTimes(left, a, right, b, schema) ?: when {
            isOpen(left, schema) || isOpen(right, schema) -> DefaultLiteralComparator.compare(a, b)
            else -> RangeOrder.natural(a, b)?.sign ?: throw IllegalArgumentException("Incomparable arguments: $a and $b")
        }
    }

    /** Whether the values of [expression] are of no one type, as those of a column of numbers and texts. */
    private fun isOpen(expression: Expression, schema: Schema): Boolean =
        RangeOrder.isOpen(expression.getType(schema)) && valueType(expression, schema)?.let { RangeOrder.isOpen(it) } == true

    /** The type of the values of [expression], null for one that is NULL in every row: the NULL of a CASE has no type of its own. */
    fun valueType(expression: Expression, schema: Schema): KClass<*>? = when {
        expression is TypedNull || (expression is ObjectLiteral && expression.value == null) -> null
        expression is IfExpression -> expression.valueType(schema)
        else -> expression.getType(schema)
    }

    /** The type that the values of all the [expressions] share, those that are NULL left out; null if all are. */
    fun sharedValueType(expressions: List<Expression>, schema: Schema): KClass<*>? = sharedType(expressions.map { valueType(it, schema) })

    /** The type that all of the [types] share, null among them that of a NULL. */
    fun sharedType(types: List<KClass<*>?>): KClass<*>? {
        var shared: KClass<*>? = null
        for (type in types) {
            if (type == null) continue
            shared = shared?.let { getSharedType(it, type) } ?: type
        }
        return shared
    }

    /**
     * The type of a value picked among those of the [expressions], as COALESCE does: that which they share, those of no type (Any) left
     * out. Numbers are decimals if there is one of no type, which may hold some; anything else is then of no type either, as it is among
     * numbers. Told by the types only, not by the values, which change.
     */
    fun typeOfValues(expressions: List<Expression>, schema: Schema): KClass<*> = typeOfValues(expressions.map { valueType(it, schema) })

    /** That of a value picked among some of the [types], null among them that of a NULL. */
    fun typeOfValues(types: List<KClass<*>?>): KClass<*> {
        var shared: KClass<*>? = null
        var isOpen = false
        for (type in types) {
            if (type == null) continue
            if (type == Any::class) isOpen = true else shared = shared?.let { getSharedType(it, type) } ?: type
        }
        return if (shared == null) Any::class else if (!isOpen) shared else if (isNumericType(shared)) Double::class else Any::class
    }
}

/**
 * Default comparator for literal values: nulls sort first, numbers compare numerically regardless of their boxed
 * type, otherwise values are compared through [Comparable], those of classes that do not compare with each other (a number
 * and a text) in the [RangeOrder], in which a range of a column is taken. A NaN compares with numbers only. Always returns
 * -1, 0 or 1.
 *
 * @author Luc Girardin
 */
object DefaultLiteralComparator : Comparator<Any?> {
    override fun compare(a: Any?, b: Any?): Int {
        if (a == null) return if (b == null) 0 else -1
        if (b == null) return 1
        return when {
            a is Long && b is Long -> a.compareTo(b)
            a is Number && b is Number -> TypeLib.compareDoubles(a.toDouble(), b.toDouble())
            a is Comparable<*> && b is Comparable<*> && !isNaN(a) && !isNaN(b) -> RangeOrder.compare(a, b)
            else -> comparePlaces(a, b)
        }.sign
    }

    /** A list, a map or an array after the texts, as a range takes them. */
    private fun comparePlaces(a: Any, b: Any): Int {
        val placeA = RangeOrder.placeOf(a)
        val placeB = RangeOrder.placeOf(b)
        if (placeA == null || placeB == null) throw IllegalArgumentException("Incomparable arguments: $a and $b")
        return RangeOrder.compare(placeA, placeB)
    }

    private fun isNaN(value: Any): Boolean = value is Number && value.toDouble().isNaN()
}
