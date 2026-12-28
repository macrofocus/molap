/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from prefuse, Copyright (c) 2004-2011 Regents of the University of California (BSD licence), and modified:
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.expression

import kotlin.math.sign
import kotlin.reflect.KClass

/**
 * Compares two sub-expressions. Numeric operands are compared numerically after promotion; other values are
 * compared with [comparator].
 *
 * @author Luc Girardin
 */
class ComparisonPredicate(
    val operation: Operation,
    left: Expression,
    right: Expression,
    val comparator: Comparator<Any?> = DefaultLiteralComparator,
) : BinaryExpression(left, right), Predicate {

    /** The comparison, with its [symbol] in an expression. */
    enum class Operation(val symbol: String) { LT("<"), GT(">"), EQ("="), NEQ("!="), LTEQ("<="), GTEQ(">=") }

    override fun getType(schema: Schema): KClass<*> = Boolean::class

    override fun getBoolean(tuple: Tuple): Boolean {
        val lType = left.getType(tuple.schema)
        val rType = right.getType(tuple.schema)
        val c = if (TypeLib.isNumericType(lType) && TypeLib.isNumericType(rType)) {
            TypeLib.compareNumeric(TypeLib.getNumericType(lType, rType), left, right, tuple)
        } else {
            val l = left.get(tuple)
            val r = right.get(tuple)
            when {
                comparator !== DefaultLiteralComparator -> comparator.compare(l, r).sign
                // Values that do not compare are not equal
                operation == Operation.EQ || operation == Operation.NEQ -> if (TypeLib.areEqual(left, l, right, r, tuple.schema)) 0 else 1
                else -> TypeLib.compare(left, l, right, r, tuple.schema)
            }
        }
        return when (operation) {
            Operation.LT -> c < 0
            Operation.GT -> c > 0
            Operation.EQ -> c == 0
            Operation.NEQ -> c != 0
            Operation.LTEQ -> c <= 0
            Operation.GTEQ -> c >= 0
        }
    }

    override fun get(tuple: Tuple): Any? = getBoolean(tuple)

    override fun toString(): String = "($left ${operation.symbol} $right)"
}

/**
 * Tests whether [middle] lies between [left] and [right], with inclusive or exclusive bounds.
 *
 * @author Luc Girardin
 */
class RangePredicate(
    val middle: Expression,
    left: Expression,
    right: Expression,
    val bounds: Bounds = Bounds.IN_IN,
    val comparator: Comparator<Any?> = DefaultLiteralComparator,
) : BinaryExpression(left, right), Predicate {

    /** IN = inclusive, EX = exclusive, for the lower then upper bound. */
    enum class Bounds { IN_IN, IN_EX, EX_IN, EX_EX }

    override fun getType(schema: Schema): KClass<*> = Boolean::class

    override fun getBoolean(tuple: Tuple): Boolean {
        val lType = left.getType(tuple.schema)
        val rType = right.getType(tuple.schema)
        val mType = middle.getType(tuple.schema)
        val c1: Int
        val c2: Int
        if (TypeLib.isNumericType(lType) && TypeLib.isNumericType(rType) && TypeLib.isNumericType(mType)) {
            val type = TypeLib.getNumericType(TypeLib.getNumericType(lType, rType), mType)
            c1 = TypeLib.compareNumeric(type, middle, left, tuple)
            c2 = TypeLib.compareNumeric(type, middle, right, tuple)
        } else {
            val x = middle.get(tuple)
            val l = left.get(tuple)
            val r = right.get(tuple)
            if (comparator !== DefaultLiteralComparator) {
                c1 = comparator.compare(x, l).sign
                c2 = comparator.compare(x, r).sign
            } else {
                c1 = TypeLib.compare(middle, x, left, l, tuple.schema)
                c2 = TypeLib.compare(middle, x, right, r, tuple.schema)
            }
        }
        return when (bounds) {
            Bounds.IN_IN -> c1 >= 0 && c2 <= 0
            Bounds.IN_EX -> c1 >= 0 && c2 < 0
            Bounds.EX_IN -> c1 > 0 && c2 <= 0
            Bounds.EX_EX -> c1 > 0 && c2 < 0
        }
    }

    override fun get(tuple: Tuple): Any? = getBoolean(tuple)

    override fun visit(visitor: ExpressionVisitor) {
        visitChildren(visitor, left, middle, right)
    }

    override fun toString(): String {
        val lop = if (bounds == Bounds.IN_IN || bounds == Bounds.IN_EX) "<=" else "<"
        val rop = if (bounds == Bounds.IN_IN || bounds == Bounds.EX_IN) "<=" else "<"
        return "($left $lop $middle AND $middle $rop $right)"
    }
}

/**
 * Negates a predicate.
 *
 * @author Luc Girardin
 */
class NotPredicate(val predicate: Predicate) : AbstractPredicate() {
    override fun getBoolean(tuple: Tuple): Boolean = !predicate.getBoolean(tuple)

    override fun visit(visitor: ExpressionVisitor) {
        visitChildren(visitor, predicate)
    }

    override fun toString(): String = "NOT $predicate"
}

/**
 * A predicate combining an arbitrary number of clauses.
 *
 * @author Luc Girardin
 */
abstract class CompositePredicate(vararg clauses: Predicate) : AbstractPredicate() {
    private val clauses: MutableList<Predicate> = clauses.toMutableList()

    /** The operator written between the clauses. */
    protected abstract val operatorName: String

    /** The number of clauses. */
    val size: Int
        get() = clauses.size

    /** The clause at the [index], from 0. */
    fun getSubPredicate(index: Int): Predicate = clauses[index]

    /** Adds a clause; fails if it is one already. */
    fun add(predicate: Predicate) {
        require(predicate !in clauses) { "Duplicate predicate." }
        clauses.add(predicate)
    }

    /** Removes a clause; returns false if it is not one. */
    fun remove(predicate: Predicate): Boolean = clauses.remove(predicate)

    /** Removes every clause. */
    fun clear() {
        clauses.clear()
    }

    /** The clauses. */
    protected val subPredicates: List<Predicate>
        get() = clauses

    override fun visit(visitor: ExpressionVisitor) {
        visitChildren(visitor, *clauses.toTypedArray())
    }

    override fun toString(): String = when (clauses.size) {
        0 -> "FALSE"
        1 -> clauses[0].toString()
        else -> clauses.joinToString(" $operatorName ", "(", ")")
    }
}

/**
 * True if all its clauses are; false without any.
 *
 * @author Luc Girardin
 */
class AndPredicate(vararg clauses: Predicate) : CompositePredicate(*clauses) {
    override val operatorName: String get() = "AND"

    override fun getBoolean(tuple: Tuple): Boolean =
        subPredicates.isNotEmpty() && subPredicates.all { it.getBoolean(tuple) }
}

/**
 * True if any of its clauses is.
 *
 * @author Luc Girardin
 */
class OrPredicate(vararg clauses: Predicate) : CompositePredicate(*clauses) {
    override val operatorName: String get() = "OR"

    override fun getBoolean(tuple: Tuple): Boolean = subPredicates.any { it.getBoolean(tuple) }
}

/**
 * True if an odd number of its clauses are.
 *
 * @author Luc Girardin
 */
class XorPredicate(vararg clauses: Predicate) : CompositePredicate(*clauses) {
    override val operatorName: String get() = "XOR"

    override fun getBoolean(tuple: Tuple): Boolean {
        var value = false
        for (p in subPredicates) {
            value = value xor p.getBoolean(tuple)
        }
        return value
    }
}

/**
 * `IF test THEN x ELSE y`. The result type is the type shared by both branches (numeric branches are promoted), that of the
 * other branch if one is NULL.
 *
 * @author Luc Girardin
 */
class IfExpression(
    val testPredicate: Predicate,
    val thenExpression: Expression,
    val elseExpression: Expression,
) : AbstractExpression() {

    override fun getType(schema: Schema): KClass<*> = valueType(schema) ?: Any::class

    /** The type on the schema of the computation last asked: a CASE of many WHENs is as many of these in each other. */
    @kotlin.concurrent.Volatile
    private var typed: Pair<Schema, KClass<*>?>? = null

    /** The type of the values; null if both branches are NULL. */
    internal fun valueType(schema: Schema): KClass<*>? {
        typed?.let { if (it.first === schema) return it.second }
        return TypeLib.sharedValueType(listOf(thenExpression, elseExpression), schema).also { if ((schema as? DataFrameSchema<*, *, *>)?.isSettled == true) typed = schema to it }
    }

    private fun branch(tuple: Tuple): Expression =
        if (testPredicate.getBoolean(tuple)) thenExpression else elseExpression

    override fun get(tuple: Tuple): Any? {
        // of a CASE of many WHENs the value itself, given its type once
        var branch = branch(tuple)
        while (branch is IfExpression) branch = branch.branch(tuple)
        val value = branch.get(tuple)
        return if (value !is Number) value else valueType(tuple.schema)?.let { widened(value, it) }
    }

    override fun getBoolean(tuple: Tuple): Boolean = branch(tuple).getBoolean(tuple)
    override fun getInt(tuple: Tuple): Int = branch(tuple).getInt(tuple)
    override fun getLong(tuple: Tuple): Long = branch(tuple).getLong(tuple)
    override fun getFloat(tuple: Tuple): Float = branch(tuple).getFloat(tuple)
    override fun getDouble(tuple: Tuple): Double = branch(tuple).getDouble(tuple)

    override fun visit(visitor: ExpressionVisitor) {
        visitChildren(visitor, testPredicate, thenExpression, elseExpression)
    }

    override fun toString(): String = "IF $testPredicate THEN $thenExpression ELSE $elseExpression"
}

/**
 * Static analysis helpers.
 *
 * @author Luc Girardin
 */
object ExpressionAnalyzer {
    /** Returns true if [expression] references at least one data field. */
    fun hasDependency(expression: Expression): Boolean = getReferencedColumns(expression).isNotEmpty()

    /** Returns the names of the data fields referenced by [expression]. */
    fun getReferencedColumns(expression: Expression): Set<String> {
        val columns = LinkedHashSet<String>()
        expression.visit(object : ExpressionVisitor {
            override fun visitExpression(expression: Expression) {
                if (expression is ColumnExpression) columns.add(expression.columnName)
            }
        })
        return columns
    }
}
