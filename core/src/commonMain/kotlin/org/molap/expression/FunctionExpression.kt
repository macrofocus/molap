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
 * A named function of the expression language, taking its arguments as sub-expressions.
 *
 * @author Luc Girardin
 */
interface ExpressionFunction : Expression {
    /** The name that the function is called by. */
    val name: String

    /** The maximum number of parameters, or [VARARGS]. */
    val parameterCount: Int

    /** The minimum number of parameters. */
    val minimumParameterCount: Int

    /** Adds an argument; fails if the function takes no more. */
    fun addParameter(expression: Expression)

    companion object {
        /** The number of parameters of a function without a limit to them. */
        const val VARARGS: Int = -1
    }
}

/**
 * Base class for functions. [parameterCount] is the maximum number of parameters ([ExpressionFunction.VARARGS] for
 * no limit) and [minimumParameterCount] the minimum.
 *
 * @author Luc Girardin
 */
abstract class FunctionExpression(
    final override val name: String,
    final override val parameterCount: Int,
    final override val minimumParameterCount: Int = if (parameterCount == ExpressionFunction.VARARGS) 0 else parameterCount,
) : AbstractExpression(), ExpressionFunction {
    private val params = ArrayList<Expression>()

    /** The arguments. */
    val parameters: List<Expression>
        get() = params

    /** The number of arguments. */
    val paramCount: Int
        get() = params.size

    /** The argument at the [index], from 0. */
    fun param(index: Int): Expression = params[index]

    override fun addParameter(expression: Expression) {
        if (parameterCount != ExpressionFunction.VARARGS && params.size + 1 > parameterCount) {
            throw IllegalStateException("Function $name takes at most $parameterCount parameter(s).")
        }
        params.add(expression)
    }

    /** Evaluates parameter [index] as a non-null string. */
    fun string(index: Int, tuple: Tuple): String =
        param(index).get(tuple)?.toString() ?: throw IllegalArgumentException("Null argument ${index + 1} to $name")

    override fun visit(visitor: ExpressionVisitor) {
        visitChildren(visitor, *params.toTypedArray())
    }

    override fun toString(): String = params.joinToString(", ", "$name(", ")")
}

/**
 * A function producing a Double.
 *
 * @author Luc Girardin
 */
open class DoubleFunction(
    name: String,
    parameterCount: Int,
    minimumParameterCount: Int = if (parameterCount == ExpressionFunction.VARARGS) 0 else parameterCount,
    private val evaluate: DoubleFunction.(Tuple) -> Double,
) : FunctionExpression(name, parameterCount, minimumParameterCount) {
    override fun getType(schema: Schema): KClass<*> = Double::class

    override fun getDouble(tuple: Tuple): Double = evaluate(tuple)
    override fun get(tuple: Tuple): Any? = getDouble(tuple)
    override fun getInt(tuple: Tuple): Int = getDouble(tuple).toInt()
    override fun getLong(tuple: Tuple): Long = getDouble(tuple).toLong()
    override fun getFloat(tuple: Tuple): Float = getDouble(tuple).toFloat()
}

/**
 * A function producing an Int.
 *
 * @author Luc Girardin
 */
open class IntFunction(
    name: String,
    parameterCount: Int,
    minimumParameterCount: Int = if (parameterCount == ExpressionFunction.VARARGS) 0 else parameterCount,
    private val evaluate: IntFunction.(Tuple) -> Int,
) : FunctionExpression(name, parameterCount, minimumParameterCount) {
    override fun getType(schema: Schema): KClass<*> = Int::class

    override fun getInt(tuple: Tuple): Int = evaluate(tuple)
    override fun get(tuple: Tuple): Any? = getInt(tuple)
    override fun getLong(tuple: Tuple): Long = getInt(tuple).toLong()
    override fun getFloat(tuple: Tuple): Float = getInt(tuple).toFloat()
    override fun getDouble(tuple: Tuple): Double = getInt(tuple).toDouble()
}

/**
 * A function producing a String.
 *
 * @author Luc Girardin
 */
open class StringFunction(
    name: String,
    parameterCount: Int,
    minimumParameterCount: Int = if (parameterCount == ExpressionFunction.VARARGS) 0 else parameterCount,
    private val evaluate: StringFunction.(Tuple) -> String,
) : FunctionExpression(name, parameterCount, minimumParameterCount) {
    override fun getType(schema: Schema): KClass<*> = String::class

    override fun get(tuple: Tuple): Any? = evaluate(tuple)
}

/**
 * A function producing a Boolean, usable as a predicate.
 *
 * @author Luc Girardin
 */
open class BooleanFunction(
    name: String,
    parameterCount: Int,
    minimumParameterCount: Int = if (parameterCount == ExpressionFunction.VARARGS) 0 else parameterCount,
    private val evaluate: BooleanFunction.(Tuple) -> Boolean,
) : FunctionExpression(name, parameterCount, minimumParameterCount), Predicate {
    override fun getType(schema: Schema): KClass<*> = Boolean::class

    override fun getBoolean(tuple: Tuple): Boolean = evaluate(tuple)
    override fun get(tuple: Tuple): Any? = getBoolean(tuple)
}

/**
 * Registry of the functions available to the expression parser. Function names are case-insensitive.
 *
 * @author Luc Girardin
 */
object FunctionTable {
    private val functions = HashMap<String, () -> ExpressionFunction>()

    init {
        registerBuiltInFunctions()
        registerMoreFunctions()
        registerLogicFunctions()
        registerTimeFunctions()
    }

    /** The (upper case) names of all registered functions. */
    val functionNames: Set<String>
        get() = functions.keys.filterTo(LinkedHashSet()) { !it.startsWith(LOGIC) }

    /** Whether there is a function of this [name], in upper or lower case. */
    fun hasFunction(name: String): Boolean = functions.containsKey(name.uppercase())

    /** Adds a function under a [name] not taken yet; [factory] makes one for each call in an expression. */
    fun addFunction(name: String, factory: () -> ExpressionFunction) {
        require(!hasFunction(name)) { "Function with that name already exists: $name" }
        functions[name.uppercase()] = factory
    }

    /** Creates a new, parameterless instance of the function [name]. */
    fun createFunction(name: String): ExpressionFunction {
        val factory = functions[name.uppercase()] ?: throw IllegalArgumentException("Unrecognized function name: $name")
        return factory()
    }
}
