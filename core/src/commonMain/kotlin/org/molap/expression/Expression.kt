/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from prefuse, Copyright (c) 2004-2011 Regents of the University of California (BSD licence), and modified:
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.expression

import kotlin.reflect.KClass

/**
 * Describes the fields an [Expression] can reference, so that the result type of an expression can be inferred
 * without evaluating it.
 *
 * @author Luc Girardin
 */
interface Schema {
    /** Returns the type of the values of [field], or `Any::class` when it is unknown. */
    fun getColumnType(field: String): KClass<*>
}

/**
 * A single record an [Expression] is evaluated against.
 *
 * @author Luc Girardin
 */
interface Tuple {
    /** The types of the fields. */
    val schema: Schema

    /** The row number of this tuple, or -1 if none. */
    val row: Int

    /** The value of the [field]. */
    operator fun get(field: String): Any?

    /** The value of the [field], which must be a number, as an integer. */
    fun getInt(field: String): Int = (get(field) as Number).toInt()
    /** The value of the [field], which must be a number, as a long. */
    fun getLong(field: String): Long = (get(field) as Number).toLong()
    /** The value of the [field], which must be a number, as a float. */
    fun getFloat(field: String): Float = (get(field) as Number).toFloat()
    /** The value of the [field], which must be a number, as a double. */
    fun getDouble(field: String): Double = (get(field) as Number).toDouble()
    /** The value of the [field], which must be a boolean. */
    fun getBoolean(field: String): Boolean = get(field) as Boolean
}

/**
 * An expression of the prefuse expression language. Given a [Tuple], an expression computes a value. Which typed
 * accessors are legal depends on the kind of expression; [getType] reports the type [get] returns.
 *
 * @author Luc Girardin
 */
interface Expression {
    /** Returns the type of the values this expression produces for tuples described by [schema]. */
    fun getType(schema: Schema): KClass<*>

    /** Shows this expression, then those it is made of, to the [visitor]. */
    fun visit(visitor: ExpressionVisitor)

    /** The value of the expression for the [tuple]. */
    fun get(tuple: Tuple): Any?
    /** The value of the expression for the [tuple], as an integer. */
    fun getInt(tuple: Tuple): Int
    /** The value of the expression for the [tuple], as a long. */
    fun getLong(tuple: Tuple): Long
    /** The value of the expression for the [tuple], as a float. */
    fun getFloat(tuple: Tuple): Float
    /** The value of the expression for the [tuple], as a double. */
    fun getDouble(tuple: Tuple): Double
    /** The value of the expression for the [tuple], as a boolean. */
    fun getBoolean(tuple: Tuple): Boolean
}

/**
 * Marker for expressions producing a boolean value, which can be combined with AND, OR, XOR and NOT.
 *
 * @author Luc Girardin
 */
interface Predicate : Expression

/**
 * Visitor walking an expression tree. [down] and [up] are called when descending into and returning from children.
 *
 * @author Luc Girardin
 */
interface ExpressionVisitor {
    /** Called with each [expression] of the tree. */
    fun visitExpression(expression: Expression)
    /** Called before each of the expressions that the last one is made of. */
    fun down() {}
    /** Called after each of them. */
    fun up() {}
}

/**
 * The base of the expressions; the values of the types that one does not give throw an [UnsupportedOperationException].
 *
 * @author Luc Girardin
 */
abstract class AbstractExpression : Expression {
    override fun visit(visitor: ExpressionVisitor) {
        visitor.visitExpression(this)
    }

    override fun get(tuple: Tuple): Any? = unsupported("get")
    override fun getInt(tuple: Tuple): Int = unsupported("getInt")
    override fun getLong(tuple: Tuple): Long = unsupported("getLong")
    override fun getFloat(tuple: Tuple): Float = unsupported("getFloat")
    override fun getDouble(tuple: Tuple): Double = unsupported("getDouble")
    override fun getBoolean(tuple: Tuple): Boolean = unsupported("getBoolean")

    private fun unsupported(method: String): Nothing =
        throw UnsupportedOperationException("$method is not supported by ${this::class.simpleName}: $this")

    /** Visits [children] between [ExpressionVisitor.down] and [ExpressionVisitor.up] calls. */
    protected fun visitChildren(visitor: ExpressionVisitor, vararg children: Expression) {
        visitor.visitExpression(this)
        for (child in children) {
            visitor.down()
            child.visit(visitor)
            visitor.up()
        }
    }
}

/**
 * The base of the expressions that are true or false.
 *
 * @author Luc Girardin
 */
abstract class AbstractPredicate : AbstractExpression(), Predicate {
    override fun getType(schema: Schema): KClass<*> = Boolean::class

    override fun get(tuple: Tuple): Any? = getBoolean(tuple)
}

/**
 * The base of the expressions of two others, [left] and [right].
 *
 * @author Luc Girardin
 */
abstract class BinaryExpression(val left: Expression, val right: Expression) : AbstractExpression() {
    override fun visit(visitor: ExpressionVisitor) {
        visitChildren(visitor, left, right)
    }
}
