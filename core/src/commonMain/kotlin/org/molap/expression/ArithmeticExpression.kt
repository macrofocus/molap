/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from prefuse, Copyright (c) 2004-2011 Regents of the University of California (BSD licence), and modified:
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.expression

import kotlin.math.floor
import kotlin.math.pow
import kotlin.reflect.KClass

/**
 * Arithmetic on two sub-expressions. The result type follows numeric promotion (double > float > long > int).
 * As an extension to prefuse, [Operation.ADD] concatenates when either operand is a String.
 *
 * @author Luc Girardin
 */
class ArithmeticExpression(val operation: Operation, left: Expression, right: Expression) :
    BinaryExpression(left, right) {

    /** The operation, with its [symbol] in an expression. */
    enum class Operation(val symbol: String) { ADD("+"), SUB("-"), MUL("*"), DIV("/"), POW("^"), MOD("%") }

    override fun getType(schema: Schema): KClass<*> {
        // a NULL is of the type of the other side
        val l = TypeLib.valueType(left, schema)
        val r = TypeLib.valueType(right, schema)
        val lType = l ?: r ?: Int::class
        val rType = r ?: lType
        if (operation == Operation.ADD && (lType == String::class || rType == String::class)) {
            return String::class
        }
        return TypeLib.getNumericType(lType, rType)
    }

    override fun get(tuple: Tuple): Any? {
        val type = getType(tuple.schema)
        return if (type == String::class) {
            (left.get(tuple)?.toString() ?: "") + (right.get(tuple)?.toString() ?: "")
        } else {
            TypeLib.numericValue(this, tuple, type)
        }
    }

    override fun getInt(tuple: Tuple): Int {
        val x = left.getInt(tuple)
        val y = right.getInt(tuple)
        return when (operation) {
            Operation.ADD -> x + y
            Operation.SUB -> x - y
            Operation.MUL -> x * y
            // by zero, a failure (a null) on every platform: Kotlin/JS would give 0
            Operation.DIV -> if (y == 0) throw ArithmeticException("/ by zero") else x / y
            Operation.POW -> x.toDouble().pow(y).toInt()
            Operation.MOD -> if (y == 0) throw ArithmeticException("/ by zero") else x % y
        }
    }

    /** The type of the result on the [schema], kept for the schema last asked (an immutable pair: no lock needed). */
    @kotlin.concurrent.Volatile
    private var typed: Pair<Schema, KClass<*>>? = null

    private fun typeOn(schema: Schema): KClass<*> {
        typed?.let { if (it.first === schema) return it.second }
        return getType(schema).also { typed = schema to it }
    }

    /** Whether a null among the columns makes the result null, told without the failure that computing it is. */
    internal fun isNull(tuple: Tuple): Boolean = typeOn(tuple.schema) != String::class && (isNull(left, tuple) || isNull(right, tuple))

    private fun isNull(e: Expression, tuple: Tuple): Boolean = when (e) {
        is ColumnExpression, is ObjectLiteral -> e.get(tuple) == null
        is ArithmeticExpression -> e.isNull(tuple)
        else -> false
    }

    override fun getLong(tuple: Tuple): Long {
        // an operation on ints in its own type, then widened: as the vectorized evaluation computes it
        if (typeOn(tuple.schema) == Int::class) return getInt(tuple).toLong()
        val x = left.getLong(tuple)
        val y = right.getLong(tuple)
        return when (operation) {
            Operation.ADD -> x + y
            Operation.SUB -> x - y
            Operation.MUL -> x * y
            Operation.DIV -> if (y == 0L) throw ArithmeticException("/ by zero") else x / y
            Operation.POW -> x.toDouble().pow(y.toDouble()).toLong()
            Operation.MOD -> if (y == 0L) throw ArithmeticException("/ by zero") else x % y
        }
    }

    override fun getFloat(tuple: Tuple): Float {
        when (typeOn(tuple.schema)) {
            Int::class -> return getInt(tuple).toFloat()
            Long::class -> return getLong(tuple).toFloat()
        }
        val x = left.getFloat(tuple)
        val y = right.getFloat(tuple)
        return when (operation) {
            Operation.ADD -> x + y
            Operation.SUB -> x - y
            Operation.MUL -> x * y
            Operation.DIV -> x / y
            Operation.POW -> x.toDouble().pow(y.toDouble()).toFloat()
            Operation.MOD -> ieeeRemainder(x.toDouble(), y.toDouble()).toFloat()
        }
    }

    /**
     * The value as a double. An operation on ints or longs is computed in its own type, then converted (1 / 2 is 0, and
     * 0 * -3 is 0.0, not -0.0, wherever the operation stands), as its type says and as the vectorized evaluation
     * computes it.
     */
    override fun getDouble(tuple: Tuple): Double {
        when (typeOn(tuple.schema)) {
            Int::class -> return getInt(tuple).toDouble()
            Long::class -> return getLong(tuple).toDouble()
        }
        val x = left.getDouble(tuple)
        val y = right.getDouble(tuple)
        return when (operation) {
            Operation.ADD -> x + y
            Operation.SUB -> x - y
            Operation.MUL -> x * y
            Operation.DIV -> x / y
            Operation.POW -> x.pow(y)
            Operation.MOD -> ieeeRemainder(x, y)
        }
    }

    override fun toString(): String = "($left ${operation.symbol} $right)"

    companion object {
        /** Floating point remainder as computed by prefuse: `f1 - round(f1 / f2) * f2`. */
        fun ieeeRemainder(f1: Double, f2: Double): Double = f1 - floor(f1 / f2 + 0.5) * f2
    }
}
