/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.expression

import kotlin.reflect.KClass

/**
 * SQL's `left || right`: the texts of both values joined, null if one of them is null or cannot be computed. In MOLAP's own language
 * `||` is OR, and `+` and CONCAT take a null as an empty text: this operator, written as [SYMBOL], comes from SqlTranslator only.
 *
 * @author Luc Girardin
 */
internal class ConcatExpression(left: Expression, right: Expression) : BinaryExpression(left, right) {
    override fun getType(schema: Schema): KClass<*> = String::class

    override fun get(tuple: Tuple): Any? {
        val a = value(left, tuple) ?: return null
        val b = value(right, tuple) ?: return null
        return a.toString() + b.toString()
    }

    // a null in arithmetic told without the failure that computing it is
    private fun value(e: Expression, tuple: Tuple): Any? = if (e is ArithmeticExpression && e.isNull(tuple)) null else e.get(tuple)

    override fun toString(): String = "($left $SYMBOL $right)"

    companion object {
        /** A character that nobody writes by mistake for one of the language. */
        const val SYMBOL = '\u2016'
    }
}
