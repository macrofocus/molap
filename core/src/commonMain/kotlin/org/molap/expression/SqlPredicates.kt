/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.expression

import kotlin.reflect.KClass

/**
 * `value IN (a, b, …)` (`NOT IN` if [negated]): whether the value equals one of the [items], as `=` does: numbers by
 * value, a number and a text never. A null value fails the row (as in SQL, where the
 * answer is unknown), in `IN` and `NOT IN` alike.
 *
 * @author Luc Girardin
 */
class InPredicate(val value: Expression, val items: List<Expression>, val negated: Boolean = false) : AbstractPredicate() {
    override fun getBoolean(tuple: Tuple): Boolean {
        val v = value.get(tuple) ?: throw NullPointerException("NULL IN (…)")
        // an item that cannot be computed or compared fails the row only if no other equals the value
        var failure: Throwable? = null
        for (item in items) {
            val isEqual = try {
                if (failure != null && item is ArithmeticExpression && item.isNull(tuple)) continue
                TypeLib.areEqual(value, v, item, item.get(tuple), tuple.schema)
            } catch (t: Throwable) {
                failure = t
                continue
            }
            if (isEqual) return !negated
        }
        failure?.let { throw it }
        return negated
    }

    override fun visit(visitor: ExpressionVisitor) {
        visitChildren(visitor, value, *items.toTypedArray())
    }

    override fun toString(): String = "($value ${if (negated) "NOT IN" else "IN"} (${items.joinToString(", ")}))"
}

/**
 * `value IS NULL` (`IS NOT NULL` if [negated]): whether the value is null, a value that cannot be computed (a null in
 * arithmetic) counting as null.
 *
 * @author Luc Girardin
 */
class IsNullPredicate(val value: Expression, val negated: Boolean = false) : AbstractPredicate() {
    override fun getBoolean(tuple: Tuple): Boolean {
        val v = try {
            value.get(tuple)
        } catch (t: Throwable) {
            null
        }
        return (v == null) != negated
    }

    override fun visit(visitor: ExpressionVisitor) {
        visitChildren(visitor, value)
    }

    override fun toString(): String = "($value IS ${if (negated) "NOT " else ""}NULL)"
}

/**
 * `value LIKE pattern` (`NOT LIKE` if [negated], `ILIKE` ignoring case if [ignoreCase]): whether the text matches
 * the pattern, `%` standing for any text and `_` for any one character, `\` escaping them. A null value fails the row.
 *
 * @author Luc Girardin
 */
class LikePredicate(val value: Expression, val pattern: Expression, val negated: Boolean = false, val ignoreCase: Boolean = false) : AbstractPredicate() {
    private var cachedPattern: String? = null
    private var cachedRegex: Regex? = null

    override fun getBoolean(tuple: Tuple): Boolean {
        val v = value.get(tuple)?.toString() ?: throw NullPointerException("NULL LIKE …")
        val p = pattern.get(tuple)?.toString() ?: throw NullPointerException("… LIKE NULL")
        val regex = if (p == cachedPattern) cachedRegex!! else regexOf(p).also { cachedPattern = p; cachedRegex = it }
        return regex.matches(v) != negated
    }

    private fun regexOf(like: String): Regex {
        val out = StringBuilder()
        var i = 0
        while (i < like.length) {
            val c = like[i]
            when {
                c == '\\' && i + 1 < like.length -> { out.append(Regex.escape(like[i + 1].toString())); i++ }
                c == '%' -> out.append("[\\s\\S]*")
                c == '_' -> out.append("[\\s\\S]")
                else -> out.append(Regex.escape(c.toString()))
            }
            i++
        }
        return if (ignoreCase) Regex(out.toString(), RegexOption.IGNORE_CASE) else Regex(out.toString())
    }

    override fun visit(visitor: ExpressionVisitor) {
        visitChildren(visitor, value, pattern)
    }

    override fun toString(): String = "($value ${if (negated) "NOT " else ""}${if (ignoreCase) "ILIKE" else "LIKE"} $pattern)"
}

/**
 * A null of the type of the other branch of a CASE without ELSE (the ELSE that is not written).
 *
 * @author Luc Girardin
 */
class TypedNull(private val typeOf: Expression) : Literal() {
    override fun getType(schema: Schema): KClass<*> = typeOf.getType(schema)
    override fun get(tuple: Tuple): Any? = null
    override fun getInt(tuple: Tuple): Int = throw NullPointerException("NULL")
    override fun getLong(tuple: Tuple): Long = throw NullPointerException("NULL")
    override fun getFloat(tuple: Tuple): Float = throw NullPointerException("NULL")
    override fun getDouble(tuple: Tuple): Double = throw NullPointerException("NULL")
    override fun getBoolean(tuple: Tuple): Boolean = throw NullPointerException("NULL")
    override fun toString(): String = "NULL"
}
