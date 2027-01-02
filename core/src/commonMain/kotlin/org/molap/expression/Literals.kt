/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from prefuse, Copyright (c) 2004-2011 Regents of the University of California (BSD licence), and modified:
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.expression

import kotlin.reflect.KClass
import kotlin.time.Instant

/**
 * Base class for constant expressions.
 *
 * @author Luc Girardin
 */
abstract class Literal : AbstractExpression()

/**
 * A numeric constant of type Int, Long, Float or Double.
 *
 * @author Luc Girardin
 */
class NumericLiteral private constructor(val value: Number, private val type: KClass<*>) : Literal() {
    constructor(x: Int) : this(x, Int::class)
    constructor(x: Long) : this(x, Long::class)
    constructor(x: Float) : this(x, Float::class)
    constructor(x: Double) : this(x, Double::class)

    override fun getType(schema: Schema): KClass<*> = type

    override fun get(tuple: Tuple): Any? = value
    override fun getInt(tuple: Tuple): Int = value.toInt()
    override fun getLong(tuple: Tuple): Long = value.toLong()
    override fun getFloat(tuple: Tuple): Float = value.toFloat()
    override fun getDouble(tuple: Tuple): Double = value.toDouble()

    /** Returns this literal multiplied by -1, keeping its type. */
    fun negate(): NumericLiteral = when (type) {
        Int::class -> NumericLiteral(-value.toInt())
        Long::class -> NumericLiteral(-value.toLong())
        Float::class -> NumericLiteral(-value.toFloat())
        else -> NumericLiteral(-value.toDouble())
    }

    override fun toString(): String = value.toString()
}

/**
 * An arbitrary constant, typically a String or `null`.
 *
 * @author Luc Girardin
 */
class ObjectLiteral(val value: Any?) : Literal() {
    /** Where the literal is in the text of the expression. */
    internal var position = 0

    /** A text as a date or time, null if it is none, in an array: read once. */
    private var read: Array<Instant?>? = null
    internal val instant: Instant? get() = (read ?: arrayOf((value as? String)?.let { instantOrNull(it) }).also { read = it })[0]

    override fun getType(schema: Schema): KClass<*> = if (value == null) Any::class else value::class

    override fun get(tuple: Tuple): Any? = value
    override fun getInt(tuple: Tuple): Int = if (value == null) throw NullPointerException("NULL") else super.getInt(tuple)
    override fun getLong(tuple: Tuple): Long = if (value == null) throw NullPointerException("NULL") else super.getLong(tuple)
    override fun getFloat(tuple: Tuple): Float = if (value == null) throw NullPointerException("NULL") else super.getFloat(tuple)
    override fun getDouble(tuple: Tuple): Double = if (value == null) throw NullPointerException("NULL") else super.getDouble(tuple)

    override fun toString(): String = if (value == null) "NULL" else "'$value'"
}

/**
 * The constants TRUE and FALSE.
 *
 * @author Luc Girardin
 */
class BooleanLiteral(val value: Boolean) : Literal(), Predicate {
    override fun getType(schema: Schema): KClass<*> = Boolean::class

    override fun get(tuple: Tuple): Any? = value
    override fun getBoolean(tuple: Tuple): Boolean = value

    override fun toString(): String = value.toString().uppercase()

    companion object {
        /** The literal TRUE. */
        val TRUE = BooleanLiteral(true)
        /** The literal FALSE. */
        val FALSE = BooleanLiteral(false)
    }
}

/**
 * A reference to the field [columnName] of the evaluated tuple.
 *
 * @author Luc Girardin
 */
class ColumnExpression(val columnName: String) : AbstractExpression(), Predicate {
    override fun getType(schema: Schema): KClass<*> = schema.getColumnType(columnName)

    override fun get(tuple: Tuple): Any? = tuple[columnName]
    override fun getInt(tuple: Tuple): Int = tuple.getInt(columnName)
    override fun getLong(tuple: Tuple): Long = tuple.getLong(columnName)
    override fun getFloat(tuple: Tuple): Float = tuple.getFloat(columnName)
    override fun getDouble(tuple: Tuple): Double = tuple.getDouble(columnName)
    override fun getBoolean(tuple: Tuple): Boolean = tuple.getBoolean(columnName)

    override fun toString(): String = "[$columnName]"
}
