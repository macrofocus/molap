/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.expression

/**
 * The functions of SQL's logic of three values, true, false and null (unknown), which MOLAP's own operators do not have: IS_TRUE and
 * IS_FALSE, never null, and those that SqlTranslator writes for a condition whose value is asked for, as in `(a = b) IS NULL`
 * ([LOGIC]). Each evaluates its operands once.
 */
internal fun FunctionTable.registerLogicFunctions() {
    addFunction(IS_TRUE) { BooleanFunction(IS_TRUE, 1) { t -> truthOf(known(param(0), t)) == true } }
    addFunction(IS_FALSE) { BooleanFunction(IS_FALSE, 1) { t -> truthOf(known(param(0), t)) == false } }
    logic("AND") { t ->
        var isKnown = true
        for (p in parameters) when (truthOf(known(p, t))) {
            false -> return@logic false
            null -> isKnown = false
            true -> {}
        }
        if (isKnown) true else null
    }
    logic("OR") { t ->
        var isKnown = true
        for (p in parameters) when (truthOf(known(p, t))) {
            true -> return@logic true
            null -> isKnown = false
            false -> {}
        }
        if (isKnown) false else null
    }
    logic("NOT") { t -> truthOf(known(param(0), t))?.not() }
    // x, y, operator
    logic("COMPARE") { t -> compared(param(0), known(param(0), t), param(1), known(param(1), t), (param(2) as ObjectLiteral).value as String, t) }
    logic("BETWEEN") { t ->
        val value = known(param(0), t)
        val isAbove = compared(param(0), value, param(1), known(param(1), t), ">=", t)
        val isBelow = compared(param(0), value, param(2), known(param(2), t), "<=", t)
        if (isAbove == false || isBelow == false) false else if (isAbove == null || isBelow == null) null else true
    }
    logic("IN") { t ->
        val value = known(param(0), t) ?: return@logic null
        var isKnown = true
        for (k in 1 until paramCount) {
            val item = known(param(k), t)
            if (item == null) isKnown = false else if (TypeLib.areEqual(param(0), value, param(k), item, t.schema)) return@logic true
        }
        if (isKnown) false else null
    }
}

internal const val IS_TRUE = "IS_TRUE"
internal const val IS_FALSE = "IS_FALSE"

/** What the names of the functions that only SqlTranslator writes start with. */
internal const val LOGIC = "__LOGIC_"
internal const val LOGIC_AND = "${LOGIC}AND"
internal const val LOGIC_OR = "${LOGIC}OR"
internal const val LOGIC_NOT = "${LOGIC}NOT"
internal const val LOGIC_COMPARE = "${LOGIC}COMPARE"

/** The comparison written as [operator] by SqlTranslator. */
internal fun operationOf(operator: String): ComparisonPredicate.Operation =
    if (operator == "<>") ComparisonPredicate.Operation.NEQ else ComparisonPredicate.Operation.entries.first { it.symbol == operator }

private fun FunctionTable.logic(name: String, evaluate: ObjectFunction.(Tuple) -> Boolean?) = addFunction(LOGIC + name) {
    ObjectFunction(LOGIC + name, ExpressionFunction.VARARGS, 1, { Boolean::class }, evaluate)
}

/**
 * The value of the operand [e]; null if it has none or cannot be computed. A null among the numbers of a condition is seen before it is
 * computed, which would fail for each row: a comparison written as such by SqlTranslator is one of numbers, null if a side is.
 */
private fun known(e: Expression, t: Tuple): Any? = if (isUnknown(e, t)) null else valueOrNull(e, t)

private fun isUnknown(e: Expression, t: Tuple): Boolean = when (e) {
    is ArithmeticExpression -> e.isNull(t)
    is ComparisonPredicate -> TypeLib.isNumericType(e.left.getType(t.schema)) && TypeLib.isNumericType(e.right.getType(t.schema)) && (isMissing(e.left, t) || isMissing(e.right, t))
    is InPredicate -> isMissing(e.value, t)
    else -> false
}

private fun isMissing(e: Expression, t: Tuple): Boolean = if (e is ColumnExpression) e.get(t) == null else isUnknown(e, t)

/** Whether the [value] is true as a condition: a boolean itself, a number if it is not 0; null of a null and of anything else. */
internal fun truthOf(value: Any?): Boolean? = when (value) {
    is Boolean -> value
    is Number -> value.toDouble() != 0.0
    else -> null
}

private fun compared(left: Expression, a: Any?, right: Expression, b: Any?, operator: String, t: Tuple): Boolean? {
    if (a == null || b == null) return null
    return when (operator) {
        "=" -> TypeLib.areEqual(left, a, right, b, t.schema)
        "<>" -> !TypeLib.areEqual(left, a, right, b, t.schema)
        "<" -> TypeLib.compare(left, a, right, b, t.schema) < 0
        ">" -> TypeLib.compare(left, a, right, b, t.schema) > 0
        "<=" -> TypeLib.compare(left, a, right, b, t.schema) <= 0
        ">=" -> TypeLib.compare(left, a, right, b, t.schema) >= 0
        else -> throw IllegalArgumentException("Unknown comparison $operator")
    }
}
