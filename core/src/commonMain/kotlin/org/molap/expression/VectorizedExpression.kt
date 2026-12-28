/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.expression

import org.molap.dataframe.BooleanColumn
import org.molap.dataframe.ColumnSlice
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DataColumnBuilder
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.NullMask
import org.molap.dataframe.ParallelGroups
import org.molap.dataframe.StringDictionary
import org.molap.dataframe.columnSlice
import org.molap.dataframe.doubleChunks
import org.molap.dataframe.longsAreObjects
import org.molap.dataframe.orderKey
import org.molap.dataframe.overChunks
import org.molap.dataframe.readValues
import kotlin.math.pow
import kotlin.reflect.KClass

/**
 * Evaluates expressions of the language of [ExpressionParser] on whole columns of a data frame at once, rather than row
 * by row: arithmetic, comparisons, AND, OR, XOR, NOT and IF over primitive arrays; a part over a single column of few
 * distinct values (a dictionary of strings) evaluated once per distinct value; any other part (functions, ranges, text)
 * row by row as the expression itself does, then combined with the rest.
 *
 * It gives what evaluating the expression row by row gives (the tuple of a row reading the columns, a failure leaving the
 * value of the row null): a null where the row-by-row evaluation fails (a null read as a number, an integer divided by
 * zero), AND and OR short-circuited from the left as they are there, numbers compared as [TypeLib.compareDoubles] compares them.
 *
 * @author Luc Girardin
 */
class VectorizedExpression<R, C, V> private constructor(
    private val frame: DataFrame<R, C, V>,
    private val expression: Expression,
) {
    private val schema = DataFrameSchema(frame).also { it.isSettled = true }
    private val n = frame.rowCount

    /** The type of the values. */
    val type: KClass<*> get() = expression.getType(schema)

    /** The rows (positions) for which the expression is true, in their order. */
    fun trueRows(): IntArray {
        val v = asBooleans(eval(expression))
        val values = v.values
        val nulls = v.nulls
        val chunks = doubleChunks(n)
        if (chunks > 1) {
            // in chunks over the processors: the rows of each counted, then written from where those before it end, into
            // an array of their exact size
            val counts = overChunks(n, chunks) { _, from, to ->
                var k = 0
                if (nulls == null) for (i in from until to) k += if (values[i]) 1 else 0
                else for (i in from until to) k += if (values[i] and !nulls[i]) 1 else 0
                k
            }
            val firsts = IntArray(chunks + 1)
            for (c in 0 until chunks) firsts[c + 1] = firsts[c] + counts[c]
            val rows = IntArray(firsts[chunks])
            overChunks(n, chunks) { c, from, to ->
                // as below, but stopping at the chunk's last true row: the write after it would be the next chunk's
                var j = firsts[c]
                val end = firsts[c + 1]
                var i = from
                if (nulls == null) {
                    while (i < to && j < end) { rows[j] = i; j += if (values[i]) 1 else 0; i++ }
                } else {
                    while (i < to && j < end) { rows[j] = i; j += if (values[i] and !nulls[i]) 1 else 0; i++ }
                }
            }
            return rows
        }
        // without a branch on the value: every row written, the next written after it only where it is true (a branch
        // would be mispredicted at every other row where about half are true)
        val rows = IntArray(n)
        var j = 0
        if (nulls == null) {
            for (i in values.indices) { rows[j] = i; j += if (values[i]) 1 else 0 }
        } else {
            for (i in values.indices) { rows[j] = i; j += if (values[i] and !nulls[i]) 1 else 0 }
        }
        return if (j == n) rows else rows.copyOf(j)
    }

    /** The values of every row, as a column of the [type] (nulls where the evaluation of a row fails). */
    fun column(): DataColumn<*> = when (val v = eval(expression)) {
        is DVec -> DoubleColumn(v.values, mask(v.nulls))
        is IVec -> IntColumn(v.values, mask(v.nulls))
        is LVec -> LongColumn(v.values, mask(v.nulls))
        is BVec -> BooleanColumn(v.values, mask(v.nulls))
        is CVec -> textColumn(v) ?: objectColumn(boxed(v))
        is OVec -> objectColumn(v.values)
    }

    private fun objectColumn(values: Array<Any?>): DataColumn<*> {
        val builder = DataColumnBuilder(type.takeIf { it != Nothing::class } ?: Any::class, n, lenient = true)
        // whole numbers among those of a Float column too, as those of a CASE are
        for (x in values) builder.add(if (type == Float::class && isWhole(x)) (x as Number).toFloat() else x)
        return builder.build()
    }

    /**
     * The texts of [v] as the dictionary [DataColumnBuilder] makes of them (equal ones one entry, the entries in the order
     * they first appear in the rows), from their codes: no text read or hashed for a row. Null where the builder makes
     * another column: not all texts, or more than half of them distinct.
     */
    private fun textColumn(v: CVec): DataColumn<*>? {
        if (type != String::class || v.entries.any { it != null && it !is String }) return null
        val texts = StringDictionary()
        val ids = IntArray(v.entries.size) { e -> (v.entries[e] as String?)?.let { texts.code(it) } ?: -1 }
        val codes = v.codes
        if (codes == null) {
            val text = v.entries[0].takeIf { n > 0 }
            return DictionaryColumn(IntArray(n).also { if (text == null) it.fill(-1) }, listOfNotNull(text), String::class)
        }
        val order = firstAppearances(codes, ids, texts.size)
        if (order.size > n / 2 + 1) return null
        val ranks = IntArray(texts.size)
        for (k in order.indices) ranks[order[k]] = k
        for (e in ids.indices) if (ids[e] >= 0) ids[e] = ranks[ids[e]]
        val out = IntArray(n)
        overChunks(n, doubleChunks(n)) { _, from, to -> gatherByCode(ids, codes, out, from, to) }
        return DictionaryColumn(out, List(order.size) { texts.values[order[it]] }, String::class)
    }

    /** The [ids] (one per entry, [distinct] of them, -1 for null) in the order they first appear in the rows of the [codes]. */
    private fun firstAppearances(codes: IntArray, ids: IntArray, distinct: Int): IntArray {
        val chunks = if (doubleChunks(n) > 1) ParallelGroups.chunks(n, distinct.toLong()) else 1
        // those of each chunk, then of the chunks in their order
        val orders = overChunks(n, chunks) { _, from, to -> firstAppearances(codes, ids, distinct, from, to) }
        if (orders.size == 1) return orders[0]
        val seen = BooleanArray(distinct)
        val order = IntArray(distinct)
        var k = 0
        for (o in orders) for (id in o) if (!seen[id]) { seen[id] = true; order[k++] = id }
        return order.copyOf(k)
    }

    // ---- vectors ---------------------------------------------------------------------------------------------------

    private sealed class Vec
    private class DVec(val values: DoubleArray, val nulls: BooleanArray?) : Vec()
    private class IVec(val values: IntArray, val nulls: BooleanArray?) : Vec()
    private class LVec(val values: LongArray, val nulls: BooleanArray?) : Vec()
    private class BVec(val values: BooleanArray, val nulls: BooleanArray?) : Vec()
    private class OVec(val values: Array<Any?>) : Vec()

    /**
     * Few values for many rows, by code: a row has the one of the [entries] at its code plus one, so that the first is that
     * of the code -1 (the null of a [DictionaryColumn]). Without [codes], every row has the first.
     */
    private class CVec(val codes: IntArray?, val entries: Array<Any?>) : Vec()

    private fun mask(nulls: BooleanArray?): NullMask? = if (nulls == null) null else NullMask.of(n) { nulls[it] }

    private fun isNull(nulls: BooleanArray?, i: Int) = nulls != null && nulls[i]

    private fun orNulls(a: BooleanArray?, b: BooleanArray?): BooleanArray? = when {
        a == null -> b
        b == null -> a
        else -> BooleanArray(n).also { out -> overChunks(n, doubleChunks(n)) { _, from, to -> for (i in from until to) out[i] = a[i] || b[i] } }
    }

    // ---- evaluation ------------------------------------------------------------------------------------------------

    private fun eval(e: Expression): Vec = when (e) {
        is NumericLiteral -> when (e.getType(schema)) {
            Int::class -> IVec(IntArray(n).also { it.fill(e.value.toInt()) }, null)
            Long::class -> LVec(LongArray(n).also { it.fill(e.value.toLong()) }, null)
            Double::class -> DVec(DoubleArray(n).also { it.fill(e.value.toDouble()) }, null)
            else -> rowByRow(e)
        }
        is BooleanLiteral -> BVec(BooleanArray(n).also { it.fill(e.value) }, null)
        is ObjectLiteral -> CVec(null, arrayOf(e.value))
        is ColumnExpression -> column(e)
        is TypedNull -> asType(OVec(arrayOfNulls(n)), e.getType(schema))
        is IsNullPredicate -> isNull(e)
        else -> dictionary(e) ?: when (e) {
            is InPredicate -> inNumbers(e) ?: rowByRow(e)
            is ArithmeticExpression -> arithmetic(e)
            is ComparisonPredicate -> comparison(e)
            is AndPredicate -> composite(e, and = true)
            is OrPredicate -> composite(e, and = false)
            is XorPredicate -> xor(e)
            is NotPredicate -> not(e)
            is IfExpression -> ifThenElse(e)
            is FunctionExpression -> if (e.name == IS_TRUE || e.name == IS_FALSE) isTruth(eval(e.param(0)), e.name == IS_TRUE) else if (e.name == LOGIC_AND || e.name == LOGIC_OR || e.name == LOGIC_NOT) logic(e) else if (e.name == LOGIC_COMPARE) logicalComparison(e) else if (e.name == TO_NUMBER && TypeLib.isNumericType(e.param(0).getType(schema))) arithmetic(ArithmeticExpression(ArithmeticExpression.Operation.ADD, e.param(0), NumericLiteral(0.0))) else rowByRow(e)
            else -> rowByRow(e)
        }
    }

    private fun column(e: ColumnExpression): Vec {
        // an unknown column fails every row, as row by row
        val key = schema.getColumnKey(e.columnName) ?: return OVec(arrayOfNulls(n))
        val type = schema.getColumnType(e.columnName)
        val slice = frame.columnSlice(key)
        if (slice != null) {
            val column = slice.column
            val a = slice.addresses
            when {
                column is DoubleColumn && type == Double::class -> return DVec(gather(column.values, a), nullsOf(slice))
                column is IntColumn && type == Int::class -> return IVec(gather(column.values, a), nullsOf(slice))
                column is LongColumn && type == Long::class -> return LVec(gather(column.values, a), nullsOf(slice))
                column is BooleanColumn && type == Boolean::class -> return BVec(gather(column.values, a), nullsOf(slice))
                // by code, but for a few rows of a large dictionary, read as below without looking at all of its texts
                column is DictionaryColumn<*> && type == String::class && column.dictionary.size <= n / 2 + 1 -> return CVec(codesOf(slice), arrayOf(null, *column.dictionary.toTypedArray()))
            }
        }
        val values = frame.readValues(key)
        return when (type) {
            Double::class -> numbers(values) { DVec(DoubleArray(n) { i -> (values[i] as? Number)?.toDouble() ?: 0.0 }, it) }
            Int::class -> numbers(values) { IVec(IntArray(n) { i -> (values[i] as? Number)?.toInt() ?: 0 }, it) }
            Long::class -> numbers(values) { LVec(LongArray(n) { i -> (values[i] as? Number)?.toLong() ?: 0L }, it) }
            Boolean::class -> {
                val nulls = if (values.any { it !is Boolean }) BooleanArray(n) { values[it] !is Boolean } else null
                BVec(BooleanArray(n) { values[it] == true }, nulls)
            }
            else -> OVec(values)
        }
    }

    /** The code of each row in the dictionary of the column of the [slice], -1 for null or a row without a value. */
    private fun codesOf(slice: ColumnSlice): IntArray = (slice.toDataColumn() as DictionaryColumn<*>).codes

    private inline fun numbers(values: Array<Any?>, make: (BooleanArray?) -> Vec): Vec {
        val nulls = if (values.any { it !is Number }) BooleanArray(values.size) { values[it] !is Number } else null
        return make(nulls)
    }

    private fun nullsOf(slice: ColumnSlice): BooleanArray? {
        val column = slice.column
        if (!column.hasNulls && slice.addresses?.any { it < 0 } != true) return null
        return BooleanArray(n) { slice.isNull(it) }
    }

    private fun gather(values: DoubleArray, a: IntArray?) = if (a == null) values else DoubleArray(a.size) { val r = a[it]; if (r < 0) 0.0 else values[r] }
    private fun gather(values: IntArray, a: IntArray?) = if (a == null) values else IntArray(a.size) { val r = a[it]; if (r < 0) 0 else values[r] }
    private fun gather(values: LongArray, a: IntArray?) = if (a == null) values else LongArray(a.size) { val r = a[it]; if (r < 0) 0L else values[r] }
    private fun gather(values: BooleanArray, a: IntArray?) = if (a == null) values else BooleanArray(a.size) { val r = a[it]; if (r < 0) false else values[r] }

    // ---- conversions between the vectors ----------------------------------------------------------------------------

    private fun asDoubles(v: Vec): DVec = when (v) {
        is DVec -> v
        is IVec -> {
            val x = v.values
            val out = DoubleArray(x.size)
            overChunks(x.size, doubleChunks(x.size)) { _, from, to -> for (i in from until to) out[i] = x[i].toDouble() }
            DVec(out, v.nulls)
        }
        is LVec -> {
            val x = v.values
            val out = DoubleArray(x.size)
            overChunks(x.size, doubleChunks(x.size)) { _, from, to -> for (i in from until to) out[i] = x[i].toDouble() }
            DVec(out, v.nulls)
        }
        is BVec, is CVec, is OVec -> {
            val values = boxed(v)
            numbers(values) { DVec(DoubleArray(values.size) { i -> (values[i] as? Number)?.toDouble() ?: 0.0 }, it) } as DVec
        }
    }

    private fun asLongs(v: Vec): LVec = when (v) {
        is LVec -> v
        is IVec -> {
            val x = v.values
            val out = LongArray(x.size)
            overChunks(x.size, doubleChunks(x.size)) { _, from, to -> for (i in from until to) out[i] = x[i].toLong() }
            LVec(out, v.nulls)
        }
        else -> {
            val values = boxed(v)
            numbers(values) { LVec(LongArray(values.size) { i -> (values[i] as? Number)?.toLong() ?: 0L }, it) } as LVec
        }
    }

    private fun asInts(v: Vec): IVec = when (v) {
        is IVec -> v
        else -> {
            val values = boxed(v)
            numbers(values) { IVec(IntArray(values.size) { i -> (values[i] as? Number)?.toInt() ?: 0 }, it) } as IVec
        }
    }

    private fun asBooleans(v: Vec): BVec = when (v) {
        is BVec -> v
        else -> {
            val values = boxed(v)
            BVec(BooleanArray(values.size) { values[it] == true }, if (values.any { it !is Boolean }) BooleanArray(values.size) { values[it] !is Boolean } else null)
        }
    }

    private fun boxed(v: Vec): Array<Any?> = when (v) {
        is DVec -> Array(n) { if (isNull(v.nulls, it)) null else v.values[it] }
        is IVec -> Array(n) { if (isNull(v.nulls, it)) null else v.values[it] }
        is LVec -> Array(n) { if (isNull(v.nulls, it)) null else v.values[it] }
        is BVec -> Array(n) { if (isNull(v.nulls, it)) null else v.values[it] }
        is CVec -> arrayOfNulls<Any?>(n).also { out ->
            val codes = v.codes
            if (codes == null) out.fill(v.entries[0])
            else overChunks(n, doubleChunks(n)) { _, from, to -> for (i in from until to) out[i] = v.entries[codes[i] + 1] }
        }
        is OVec -> v.values
    }

    private fun asType(v: Vec, type: KClass<*>): Vec = when (type) {
        Double::class -> asDoubles(v)
        Long::class -> asLongs(v)
        Int::class -> asInts(v)
        Boolean::class -> asBooleans(v)
        else -> if (v is CVec) v else OVec(boxed(v))
    }

    // ---- operations ------------------------------------------------------------------------------------------------

    private fun arithmetic(e: ArithmeticExpression): Vec {
        val type = e.getType(schema)
        if (type != Double::class && type != Long::class && type != Int::class) return rowByRow(e)
        val op = e.operation
        val chunks = doubleChunks(n)
        return when (type) {
            Double::class -> {
                // the sides read where they are: ints converted row by row, a number not repeated for every row
                val a = doubleOperand(e.left)
                val b = doubleOperand(e.right)
                val out = DoubleArray(n)
                when (op) {
                    ArithmeticExpression.Operation.ADD -> combine(out, chunks, a, b) { x, y -> x + y }
                    ArithmeticExpression.Operation.SUB -> combine(out, chunks, a, b) { x, y -> x - y }
                    ArithmeticExpression.Operation.MUL -> combine(out, chunks, a, b) { x, y -> x * y }
                    ArithmeticExpression.Operation.DIV -> combine(out, chunks, a, b) { x, y -> x / y }
                    ArithmeticExpression.Operation.POW -> combine(out, chunks, a, b) { x, y -> x.pow(y) }
                    ArithmeticExpression.Operation.MOD -> combine(out, chunks, a, b) { x, y -> ArithmeticExpression.ieeeRemainder(x, y) }
                }
                DVec(out, orNulls(a.nulls, b.nulls))
            }
            Long::class -> {
                val k = constant(e.right)?.toLong()
                if (k != null && k != 0L) {
                    // by a number (not zero): it is not repeated for every row
                    val l = asLongs(eval(e.left))
                    val x = l.values
                    val out = LongArray(n)
                    when (op) {
                        ArithmeticExpression.Operation.ADD -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] + k }
                        ArithmeticExpression.Operation.SUB -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] - k }
                        ArithmeticExpression.Operation.MUL -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] * k }
                        ArithmeticExpression.Operation.DIV -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] / k }
                        ArithmeticExpression.Operation.MOD -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] % k }
                        ArithmeticExpression.Operation.POW -> { val p = k.toDouble(); overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i].toDouble().pow(p).toLong() } }
                    }
                    return LVec(out, l.nulls)
                }
                val l = asLongs(eval(e.left))
                val r = asLongs(eval(e.right))
                val x = l.values
                val y = r.values
                val out = LongArray(n)
                var nulls = orNulls(l.nulls, r.nulls)
                when (op) {
                    ArithmeticExpression.Operation.ADD -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] + y[i] }
                    ArithmeticExpression.Operation.SUB -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] - y[i] }
                    ArithmeticExpression.Operation.MUL -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] * y[i] }
                    ArithmeticExpression.Operation.POW -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i].toDouble().pow(y[i].toDouble()).toLong() }
                    ArithmeticExpression.Operation.DIV, ArithmeticExpression.Operation.MOD -> {
                        val div = op == ArithmeticExpression.Operation.DIV
                        if (overChunks(n, chunks) { _, from, to -> (from until to).none { y[it] == 0L } }.all { it }) {
                            // no division by zero: no row becomes null
                            if (div) overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] / y[i] }
                            else overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] % y[i] }
                        } else {
                            for (i in 0 until n) {
                                if (y[i] == 0L) {
                                    if (nulls == null || nulls === l.nulls || nulls === r.nulls) nulls = nulls?.copyOf() ?: BooleanArray(n)
                                    nulls[i] = true
                                } else out[i] = if (div) x[i] / y[i] else x[i] % y[i]
                            }
                        }
                    }
                }
                LVec(out, nulls)
            }
            else -> {
                val k = constant(e.right)?.toInt()
                if (k != null && k != 0) {
                    val l = asInts(eval(e.left))
                    val x = l.values
                    val out = IntArray(n)
                    when (op) {
                        ArithmeticExpression.Operation.ADD -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] + k }
                        ArithmeticExpression.Operation.SUB -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] - k }
                        ArithmeticExpression.Operation.MUL -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] * k }
                        ArithmeticExpression.Operation.DIV -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] / k }
                        ArithmeticExpression.Operation.MOD -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] % k }
                        ArithmeticExpression.Operation.POW -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i].toDouble().pow(k).toInt() }
                    }
                    return IVec(out, l.nulls)
                }
                val l = asInts(eval(e.left))
                val r = asInts(eval(e.right))
                val x = l.values
                val y = r.values
                val out = IntArray(n)
                var nulls = orNulls(l.nulls, r.nulls)
                when (op) {
                    ArithmeticExpression.Operation.ADD -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] + y[i] }
                    ArithmeticExpression.Operation.SUB -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] - y[i] }
                    ArithmeticExpression.Operation.MUL -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] * y[i] }
                    ArithmeticExpression.Operation.POW -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i].toDouble().pow(y[i]).toInt() }
                    ArithmeticExpression.Operation.DIV, ArithmeticExpression.Operation.MOD -> {
                        val div = op == ArithmeticExpression.Operation.DIV
                        if (overChunks(n, chunks) { _, from, to -> (from until to).none { y[it] == 0 } }.all { it }) {
                            if (div) overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] / y[i] }
                            else overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = x[i] % y[i] }
                        } else {
                            for (i in 0 until n) {
                                if (y[i] == 0) {
                                    if (nulls == null || nulls === l.nulls || nulls === r.nulls) nulls = nulls?.copyOf() ?: BooleanArray(n)
                                    nulls[i] = true
                                } else out[i] = if (div) x[i] / y[i] else x[i] % y[i]
                            }
                        }
                    }
                }
                IVec(out, nulls)
            }
        }
    }

    /** A side of an operation on doubles: a column of doubles, a column of ints read as doubles, or one number for every row. */
    private class DoubleOperand(val doubles: DoubleArray?, val ints: IntArray?, val constant: Double, val nulls: BooleanArray?)

    private fun doubleOperand(e: Expression): DoubleOperand {
        constant(e)?.let { return DoubleOperand(null, null, it.toDouble(), null) }
        return when (val v = eval(e)) {
            is DVec -> DoubleOperand(v.values, null, 0.0, v.nulls)
            is IVec -> DoubleOperand(null, v.values, 0.0, v.nulls)
            else -> asDoubles(v).let { DoubleOperand(it.values, null, 0.0, it.nulls) }
        }
    }

    /** [out] set to [f] of the values of [a] and [b] at each row, in [chunks] over the processors. */
    private inline fun combine(out: DoubleArray, chunks: Int, a: DoubleOperand, b: DoubleOperand, crossinline f: (Double, Double) -> Double) {
        val ad = a.doubles; val ai = a.ints; val ac = a.constant
        val bd = b.doubles; val bi = b.ints; val bc = b.constant
        overChunks(out.size, chunks) { _, from, to ->
            when {
                ad != null && bd != null -> for (i in from until to) out[i] = f(ad[i], bd[i])
                ad != null && bi != null -> for (i in from until to) out[i] = f(ad[i], bi[i].toDouble())
                ai != null && bd != null -> for (i in from until to) out[i] = f(ai[i].toDouble(), bd[i])
                ai != null && bi != null -> for (i in from until to) out[i] = f(ai[i].toDouble(), bi[i].toDouble())
                ad != null -> for (i in from until to) out[i] = f(ad[i], bc)
                ai != null -> for (i in from until to) out[i] = f(ai[i].toDouble(), bc)
                bd != null -> for (i in from until to) out[i] = f(ac, bd[i])
                bi != null -> for (i in from until to) out[i] = f(ac, bi[i].toDouble())
                else -> { val c = f(ac, bc); for (i in from until to) out[i] = c }
            }
        }
    }

    /** AND, OR and NOT as in SQL ([LOGIC]): false with a false, true with a true, whatever else is null. */
    private fun logic(e: FunctionExpression): Vec {
        val chunks = doubleChunks(n)
        // whether one decides the result (a false of AND, a true of OR), whether one is null
        val decided = BooleanArray(n)
        val unknown = BooleanArray(n)
        val decisive = e.name == LOGIC_OR
        for (k in 0 until e.paramCount) {
            val v = eval(e.param(k))
            val isDecided = (isTruth(v, decisive) as BVec).values
            val isOther = (isTruth(v, !decisive) as BVec).values
            overChunks(n, chunks) { _, from, to ->
                for (i in from until to) if (isDecided[i]) decided[i] = true else if (!isOther[i]) unknown[i] = true
            }
        }
        // NOT x is as AND of x alone, turned around
        val out = BooleanArray(n)
        overChunks(n, chunks) { _, from, to ->
            for (i in from until to) {
                out[i] = if (e.name == LOGIC_NOT) decided[i] else decided[i] == decisive
                if (decided[i]) unknown[i] = false
            }
        }
        return BVec(out, unknown)
    }

    /** A comparison as in SQL ([LOGIC]): of numbers as those of MOLAP, which are null where a side is. */
    private fun logicalComparison(e: FunctionExpression): Vec {
        val type = try { TypeLib.getNumericType(e.param(0).getType(schema), e.param(1).getType(schema)) } catch (t: IllegalArgumentException) { null }
        if (type != Double::class && type != Long::class && type != Int::class) return rowByRow(e)
        return comparison(ComparisonPredicate(operationOf((e.param(2) as ObjectLiteral).value as String), e.param(0), e.param(1)))
    }

    /** Where the values of [v], as conditions, are [wanted] (true or false): never null. */
    private fun isTruth(v: Vec, wanted: Boolean): Vec {
        val out = BooleanArray(n)
        val chunks = doubleChunks(n)
        when (v) {
            is BVec -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = v.values[i] == wanted && !isNull(v.nulls, i) }
            is IVec -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = (v.values[i] != 0) == wanted && !isNull(v.nulls, i) }
            is LVec -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = (v.values[i] != 0L) == wanted && !isNull(v.nulls, i) }
            is DVec -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = (v.values[i] != 0.0) == wanted && !isNull(v.nulls, i) }
            is CVec, is OVec -> boxed(v).let { values -> overChunks(n, chunks) { _, from, to -> for (i in from until to) out[i] = truthOf(values[i]) == wanted } }
        }
        return BVec(out, null)
    }

    private fun comparison(e: ComparisonPredicate): Vec {
        val lType = e.left.getType(schema)
        val rType = e.right.getType(schema)
        if (e.comparator !== DefaultLiteralComparator || !TypeLib.isNumericType(lType) || !TypeLib.isNumericType(rType)) return rowByRow(e)
        val type = TypeLib.getNumericType(lType, rType)
        if (type != Double::class && type != Long::class && type != Int::class) return rowByRow(e)
        // a column compared to a number: the number not repeated for every row, a literal on the left turned around
        val rightConstant = constant(e.right)
        val leftConstant = if (rightConstant == null) constant(e.left) else null
        if (rightConstant != null || leftConstant != null) {
            val operation = if (rightConstant != null) e.operation else mirrored(e.operation)
            val v = eval(if (rightConstant != null) e.left else e.right)
            val c = rightConstant ?: leftConstant!!
            val out = BooleanArray(n)
            return when (type) {
                Double::class -> asDoubles(v).let { x -> compareToConstant(x.values, c.toDouble(), operation, out); BVec(out, x.nulls) }
                Long::class -> asLongs(v).let { x ->
                    val y = x.values
                    val k = c.toLong()
                    compareInto(out, operation, { y[it] < k }, { y[it] > k }, { y[it] == k })
                    BVec(out, x.nulls)
                }
                else -> asInts(v).let { x ->
                    val y = x.values
                    val k = c.toInt()
                    compareInto(out, operation, { y[it] < k }, { y[it] > k }, { y[it] == k })
                    BVec(out, x.nulls)
                }
            }
        }
        val out = BooleanArray(n)
        val nulls: BooleanArray?
        when (type) {
            Double::class -> {
                val l = asDoubles(eval(e.left))
                val r = asDoubles(eval(e.right))
                val x = l.values
                val y = r.values
                if (longsAreObjects) {
                    compareInto(out, e.operation, { TypeLib.compareDoubles(x[it], y[it]) < 0 }, { TypeLib.compareDoubles(x[it], y[it]) > 0 }, { TypeLib.compareDoubles(x[it], y[it]) == 0 })
                } else {
                    // a comparison branches on NaN at every row: its order is that of these keys, compared as longs (+ 0.0: 0.0 of -0.0)
                    compareInto(out, e.operation, { orderKey(x[it] + 0.0) < orderKey(y[it] + 0.0) }, { orderKey(x[it] + 0.0) > orderKey(y[it] + 0.0) }, { orderKey(x[it] + 0.0) == orderKey(y[it] + 0.0) })
                }
                nulls = orNulls(l.nulls, r.nulls)
            }
            Long::class -> {
                val l = asLongs(eval(e.left))
                val r = asLongs(eval(e.right))
                val x = l.values
                val y = r.values
                compareInto(out, e.operation, { x[it] < y[it] }, { x[it] > y[it] }, { x[it] == y[it] })
                nulls = orNulls(l.nulls, r.nulls)
            }
            else -> {
                val l = asInts(eval(e.left))
                val r = asInts(eval(e.right))
                val x = l.values
                val y = r.values
                compareInto(out, e.operation, { x[it] < y[it] }, { x[it] > y[it] }, { x[it] == y[it] })
                nulls = orNulls(l.nulls, r.nulls)
            }
        }
        return BVec(out, nulls)
    }

    /** The number of a numeric literal of type Int, Long or Double, as the literal has it; null for anything else. */
    private fun constant(e: Expression): Number? = if (e !is NumericLiteral) null else when (e.getType(schema)) {
        Int::class -> e.value.toInt()
        Long::class -> e.value.toLong()
        Double::class -> e.value.toDouble()
        else -> null
    }

    /** The comparison with its sides swapped: `c < x` is `x > c`. */
    private fun mirrored(operation: ComparisonPredicate.Operation) = when (operation) {
        ComparisonPredicate.Operation.LT -> ComparisonPredicate.Operation.GT
        ComparisonPredicate.Operation.GT -> ComparisonPredicate.Operation.LT
        ComparisonPredicate.Operation.LTEQ -> ComparisonPredicate.Operation.GTEQ
        ComparisonPredicate.Operation.GTEQ -> ComparisonPredicate.Operation.LTEQ
        ComparisonPredicate.Operation.EQ, ComparisonPredicate.Operation.NEQ -> operation
    }

    /**
     * [out] set by the [operation], from whether each row is less than ([lt]), greater than ([gt]) or equal to ([eq])
     * the other side: one test a row, no array of signs; in chunks over the processors where there are rows enough.
     */
    private inline fun compareInto(out: BooleanArray, operation: ComparisonPredicate.Operation, crossinline lt: (Int) -> Boolean, crossinline gt: (Int) -> Boolean, crossinline eq: (Int) -> Boolean) {
        val chunks = doubleChunks(out.size)
        when (operation) {
            ComparisonPredicate.Operation.LT -> overChunks(out.size, chunks) { _, from, to -> for (i in from until to) out[i] = lt(i) }
            ComparisonPredicate.Operation.GT -> overChunks(out.size, chunks) { _, from, to -> for (i in from until to) out[i] = gt(i) }
            ComparisonPredicate.Operation.EQ -> overChunks(out.size, chunks) { _, from, to -> for (i in from until to) out[i] = eq(i) }
            ComparisonPredicate.Operation.NEQ -> overChunks(out.size, chunks) { _, from, to -> for (i in from until to) out[i] = !eq(i) }
            ComparisonPredicate.Operation.LTEQ -> overChunks(out.size, chunks) { _, from, to -> for (i in from until to) out[i] = !gt(i) }
            ComparisonPredicate.Operation.GTEQ -> overChunks(out.size, chunks) { _, from, to -> for (i in from until to) out[i] = !lt(i) }
        }
    }

    /**
     * [out] set by comparing the doubles [x] to [c] as [TypeLib.compareDoubles] does (NaN above every number and equal to
     * itself, the zeros the same), with the operators of doubles, which do not branch: NaN is the only value not equal to itself.
     */
    private fun compareToConstant(x: DoubleArray, c: Double, operation: ComparisonPredicate.Operation, out: BooleanArray) {
        if (c.isNaN()) {
            // every number below it, NaN equal to it
            compareInto(out, operation, { x[it] == x[it] }, { false }, { x[it] != x[it] })
            return
        }
        compareInto(out, operation, { x[it] < c }, { val v = x[it]; (v > c) or (v != v) }, { x[it] == c })
    }

    /** AND (OR): null where the left is null, false (true) where it is false (true), else the right, clause by clause. */
    private fun composite(e: CompositePredicate, and: Boolean): Vec {
        if (e.size == 0) return BVec(BooleanArray(n).also { it.fill(!and) }, null)
        var acc = asBooleans(eval(e.getSubPredicate(0)))
        val chunks = doubleChunks(n)
        for (k in 1 until e.size) {
            val next = asBooleans(eval(e.getSubPredicate(k)))
            val a = acc.values
            val b = next.values
            val values = BooleanArray(n)
            val aNulls = acc.nulls
            val bNulls = next.nulls
            if (aNulls == null && bNulls == null) {
                // no nulls: the right where the left does not decide is the left AND (OR) the right, without a branch
                if (and) overChunks(n, chunks) { _, from, to -> for (i in from until to) values[i] = a[i] and b[i] }
                else overChunks(n, chunks) { _, from, to -> for (i in from until to) values[i] = a[i] or b[i] }
                acc = BVec(values, null)
                continue
            }
            // the left where it decides (null, or false for AND, true for OR), else the right; null where the one taken is
            val nulls = BooleanArray(n)
            val anyNull = overChunks(n, chunks) { _, from, to ->
                var any = false
                for (i in from until to) {
                    val decided = (aNulls != null && aNulls[i]) || a[i] != and
                    val isNull = if (decided) aNulls != null && aNulls[i] else bNulls != null && bNulls[i]
                    values[i] = if (decided) a[i] else b[i]
                    nulls[i] = isNull
                    any = any or isNull
                }
                any
            }.any { it }
            acc = BVec(values, if (anyNull) nulls else null)
        }
        return acc
    }

    private fun xor(e: XorPredicate): Vec {
        val values = BooleanArray(n)
        var nulls: BooleanArray? = null
        val chunks = doubleChunks(n)
        for (k in 0 until e.size) {
            val next = asBooleans(eval(e.getSubPredicate(k)))
            val b = next.values
            overChunks(n, chunks) { _, from, to -> for (i in from until to) values[i] = values[i] xor b[i] }
            nulls = orNulls(nulls, next.nulls)
        }
        return BVec(values, nulls)
    }

    private fun not(e: NotPredicate): Vec {
        val v = asBooleans(eval(e.predicate))
        val a = v.values
        val values = BooleanArray(n)
        overChunks(n, doubleChunks(n)) { _, from, to -> for (i in from until to) values[i] = !a[i] }
        return BVec(values, v.nulls)
    }

    private fun ifThenElse(e: IfExpression): Vec {
        val type = e.getType(schema)
        val test = asBooleans(eval(e.testPredicate))
        val t = test.values
        val a = branch(e.thenExpression, type)
        val b = branch(e.elseExpression, type)
        val chunks = doubleChunks(n)
        return when (type) {
            Double::class -> {
                val x = (a as DVec).values
                val y = (b as DVec).values
                val out = DoubleArray(n)
                overChunks(n, chunks) { _, from, to -> choose(t, x, y, out, from, to) }
                DVec(out, chosenNulls(test, a.nulls, b.nulls))
            }
            Long::class -> {
                val x = (a as LVec).values
                val y = (b as LVec).values
                val out = LongArray(n)
                overChunks(n, chunks) { _, from, to -> choose(t, x, y, out, from, to) }
                LVec(out, chosenNulls(test, a.nulls, b.nulls))
            }
            Int::class -> {
                val x = (a as IVec).values
                val y = (b as IVec).values
                val out = IntArray(n)
                overChunks(n, chunks) { _, from, to -> choose(t, x, y, out, from, to) }
                IVec(out, chosenNulls(test, a.nulls, b.nulls))
            }
            Boolean::class -> {
                val x = (a as BVec).values
                val y = (b as BVec).values
                val out = BooleanArray(n)
                overChunks(n, chunks) { _, from, to -> choose(t, x, y, out, from, to) }
                BVec(out, chosenNulls(test, a.nulls, b.nulls))
            }
            else -> chosenCodes(test, a, b) ?: OVec(arrayOfNulls<Any?>(n).also { out ->
                overChunks(n, chunks) { _, from, to -> for (i in from until to) if (!isNull(test.nulls, i)) out[i] = valueAt(if (t[i]) a else b, i) }
            })
        }
    }

    /** The values of a branch of an IF of the [type]; a number or a boolean the same for every row as a single value. */
    private fun branch(e: Expression, type: KClass<*>): Vec {
        val number = constant(e)
        return when {
            number != null && type == Double::class -> DVec(doubleArrayOf(number.toDouble()), null)
            number != null && type == Long::class -> LVec(longArrayOf(number.toLong()), null)
            number != null && type == Int::class -> IVec(intArrayOf(number.toInt()), null)
            e is BooleanLiteral && type == Boolean::class -> BVec(booleanArrayOf(e.value), null)
            else -> asType(eval(e), type)
        }
    }

    /** Which rows of an IF are null: its test, or the branch it takes ([a] if true, else [b]); null if none is. */
    private fun chosenNulls(test: BVec, a: BooleanArray?, b: BooleanArray?): BooleanArray? {
        val nulls = test.nulls
        if (nulls == null && a == null && b == null) return null
        val out = BooleanArray(n)
        return out.takeIf { overChunks(n, doubleChunks(n)) { _, from, to -> chooseNulls(test.values, nulls, a, b, out, from, to) }.any { it } }
    }

    /**
     * An IF of two branches of few values: by codes, among the entries of the one then those of the other (equal ones
     * made one by [textColumn]). Null if a branch is not of such values, or if they are too many together for the rows.
     */
    private fun chosenCodes(test: BVec, a: Vec, b: Vec): CVec? {
        if (a !is CVec || b !is CVec || a.entries.size + b.entries.size > maxOf(MANY_ENTRIES, n / 2)) return null
        // null first, for the rows whose test is
        val entries = arrayOf(null, *a.entries, *b.entries)
        val codes = IntArray(n)
        overChunks(n, doubleChunks(n)) { _, from, to -> chooseCodes(test.values, test.nulls, a.codes, b.codes, a.entries.size, codes, from, to) }
        return CVec(codes, entries)
    }

    private fun valueAt(v: Vec, i: Int): Any? = when (v) {
        is CVec -> v.entries[if (v.codes == null) 0 else v.codes[i] + 1]
        is OVec -> v.values[i]
        else -> error("Not values held boxed")
    }

    /** IS [NOT] NULL: from the nulls of the value (a failure of its evaluation counting as null). */
    private fun isNull(e: IsNullPredicate): Vec {
        val v = eval(e.value)
        val out = BooleanArray(n)
        if (v is CVec) {
            // whether each entry is null, by code
            val table = BooleanArray(v.entries.size) { (v.entries[it] == null) != e.negated }
            val codes = v.codes
            if (codes == null) out.fill(table[0]) else overChunks(n, doubleChunks(n)) { _, from, to -> gatherByCode(table, codes, out, from, to) }
            return BVec(out, null)
        }
        val nulls = when (v) {
            is DVec -> v.nulls
            is IVec -> v.nulls
            is LVec -> v.nulls
            is BVec -> v.nulls
            is CVec, is OVec -> null
        }
        val values = (v as? OVec)?.values
        when {
            nulls != null -> overChunks(n, doubleChunks(n)) { _, from, to -> for (i in from until to) out[i] = nulls[i] != e.negated }
            values != null -> overChunks(n, doubleChunks(n)) { _, from, to -> for (i in from until to) out[i] = (values[i] == null) != e.negated }
            else -> out.fill(e.negated)
        }
        return BVec(out, null)
    }

    /** IN of numbers among numeric literals, through a set of their doubles (+ 0.0: 0.0 of -0.0); null for any other IN. */
    private fun inNumbers(e: InPredicate): Vec? {
        val type = e.value.getType(schema)
        // longs compared exactly row by row (beyond 2^53 their doubles collide)
        if (!TypeLib.isNumericType(type) || type == Long::class) return null
        val items = e.items.map { (it as? NumericLiteral)?.value ?: return null }
        val v = asDoubles(eval(e.value))
        val set = items.mapTo(HashSet()) { it.toDouble() + 0.0 }
        return BVec(BooleanArray(n) { ((v.values[it] + 0.0) in set) != e.negated }, v.nulls)
    }

    // ---- a part over one column of few distinct values ---------------------------------------------------------------

    /**
     * The part [e] evaluated once per distinct value of the single column it reads, if that column is held in a
     * dictionary of at most a quarter as many values as rows; null otherwise.
     */
    private fun dictionary(e: Expression): Vec? {
        val fields = HashSet<String>()
        var other = false
        e.visit(object : ExpressionVisitor {
            override fun visitExpression(expression: Expression) {
                if (expression is ColumnExpression) fields.add(expression.columnName)
                // not of the value of the column alone: a number drawn, the number of the row
                if (expression is FunctionExpression && (expression.name.equals("RAND", ignoreCase = true) || expression.name.equals("ROW", ignoreCase = true))) other = true
            }
        })
        if (other || fields.size != 1) return null
        val name = fields.first()
        val key = schema.getColumnKey(name) ?: return null
        val slice = frame.columnSlice(key) ?: return null
        val column = slice.column as? DictionaryColumn<*> ?: return null
        val dictionary = column.dictionary
        if (dictionary.size * 4 > n) return null
        val type = e.getType(schema)
        val tuple = ValueTuple(schema, name)
        // the value for null (code -1) at 0, then one per entry of the dictionary
        val table = arrayOfNulls<Any?>(dictionary.size + 1)
        for (k in -1 until dictionary.size) {
            tuple.value = if (k < 0) null else dictionary[k]
            table[k + 1] = evaluate(e, tuple, type)
        }
        // then gathered by the code of each row, from arrays of the type
        val codes = codesOf(slice)
        val chunks = doubleChunks(n)
        return when (val t = asType(OVec(table), type)) {
            is DVec -> DoubleArray(n).let { out -> overChunks(n, chunks) { _, from, to -> gatherByCode(t.values, codes, out, from, to) }; DVec(out, nullsByCode(t.nulls, codes)) }
            is IVec -> IntArray(n).let { out -> overChunks(n, chunks) { _, from, to -> gatherByCode(t.values, codes, out, from, to) }; IVec(out, nullsByCode(t.nulls, codes)) }
            is LVec -> LongArray(n).let { out -> overChunks(n, chunks) { _, from, to -> gatherByCode(t.values, codes, out, from, to) }; LVec(out, nullsByCode(t.nulls, codes)) }
            is BVec -> BooleanArray(n).let { out -> overChunks(n, chunks) { _, from, to -> gatherByCode(t.values, codes, out, from, to) }; BVec(out, nullsByCode(t.nulls, codes)) }
            is CVec, is OVec -> CVec(codes, table)
        }
    }

    /** Which rows of the [codes] are null, from whether each entry is; null if none is. */
    private fun nullsByCode(entries: BooleanArray?, codes: IntArray): BooleanArray? {
        if (entries == null) return null
        val nulls = BooleanArray(n)
        return nulls.takeIf { overChunks(n, doubleChunks(n)) { _, from, to -> gatherByCode(entries, codes, nulls, from, to) }.any { it } }
    }

    /** A tuple whose only field ([field]) has the [value]. */
    private class ValueTuple(override val schema: Schema, private val field: String) : Tuple {
        override var row: Int = 0
        var value: Any? = null
        override fun get(field: String): Any? = if (field == this.field) value else throw IllegalArgumentException("Unknown field: $field")
    }

    // ---- row by row ------------------------------------------------------------------------------------------------

    /** The part [e] evaluated row by row as the expression does, each row's failure a null. */
    private fun rowByRow(e: Expression): Vec {
        val type = e.getType(schema)
        val tuple = SliceTuple(schema)
        val values = arrayOfNulls<Any?>(n)
        for (i in 0 until n) {
            tuple.row = i
            values[i] = evaluate(e, tuple, type)
        }
        return asType(OVec(values), type)
    }

    private fun evaluate(e: Expression, tuple: Tuple, type: KClass<*>): Any? = try {
        when (type) {
            // the value of an ObjectFunction or an IF may be null: no exception for each such row
            Double::class -> if (e is ObjectFunction || e is IfExpression) (e.get(tuple) as Number?)?.toDouble() else e.getDouble(tuple)
            Long::class -> if (e is ObjectFunction || e is IfExpression) (e.get(tuple) as Number?)?.toLong() else e.getLong(tuple)
            Int::class -> if (e is ObjectFunction || e is IfExpression) (e.get(tuple) as Number?)?.toInt() else e.getInt(tuple)
            Boolean::class -> if (e is ObjectFunction || e is IfExpression) e.get(tuple) as Boolean? else e.getBoolean(tuple)
            else -> e.get(tuple)
        }
    } catch (t: Throwable) {
        null
    }

    companion object {
        /** The entries of the branches of an IF that are always worth coding ([chosenCodes]), however few the rows. */
        private const val MANY_ENTRIES = 32

        /** The [expression] (parsed) to evaluate on the columns of the [frame]. */
        fun <R, C, V> of(frame: DataFrame<R, C, V>, expression: Expression): VectorizedExpression<R, C, V> = VectorizedExpression(frame, expression)

        /** The [expression] (text in the language of [ExpressionParser]) to evaluate on the columns of the [frame]. */
        fun <R, C, V> of(frame: DataFrame<R, C, V>, expression: String): VectorizedExpression<R, C, V> =
            VectorizedExpression(frame, ExpressionParser.parse(expression))
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// The loops over the rows from [from] until [to], each a method of its own over arrays

/** [out] set to the entry of the [table] at the code of each row plus one. */
private fun gatherByCode(table: DoubleArray, codes: IntArray, out: DoubleArray, from: Int, to: Int) {
    for (i in from until to) out[i] = table[codes[i] + 1]
}

private fun gatherByCode(table: IntArray, codes: IntArray, out: IntArray, from: Int, to: Int) {
    for (i in from until to) out[i] = table[codes[i] + 1]
}

private fun gatherByCode(table: LongArray, codes: IntArray, out: LongArray, from: Int, to: Int) {
    for (i in from until to) out[i] = table[codes[i] + 1]
}

/** As the others; whether one of the rows is true. */
private fun gatherByCode(table: BooleanArray, codes: IntArray, out: BooleanArray, from: Int, to: Int): Boolean {
    var any = false
    for (i in from until to) {
        val x = table[codes[i] + 1]
        out[i] = x
        any = any or x
    }
    return any
}

/** The [ids] in the order they first appear in the rows, read until all [distinct] ones have. */
private fun firstAppearances(codes: IntArray, ids: IntArray, distinct: Int, from: Int, to: Int): IntArray {
    val seen = BooleanArray(distinct)
    val order = IntArray(distinct)
    var k = 0
    var i = from
    while (i < to && k < distinct) {
        val id = ids[codes[i] + 1]
        if (id >= 0 && !seen[id]) { seen[id] = true; order[k++] = id }
        i++
    }
    return order.copyOf(k)
}

/** [out] set to the value of [a] where the [test] is true, else of [b], each of a value per row or of one for all. */
private fun choose(test: BooleanArray, a: DoubleArray, b: DoubleArray, out: DoubleArray, from: Int, to: Int) {
    val x = everyRow(a.size)
    val y = everyRow(b.size)
    for (i in from until to) out[i] = if (test[i]) a[i and x] else b[i and y]
}

private fun choose(test: BooleanArray, a: IntArray, b: IntArray, out: IntArray, from: Int, to: Int) {
    val x = everyRow(a.size)
    val y = everyRow(b.size)
    for (i in from until to) out[i] = if (test[i]) a[i and x] else b[i and y]
}

private fun choose(test: BooleanArray, a: LongArray, b: LongArray, out: LongArray, from: Int, to: Int) {
    val x = everyRow(a.size)
    val y = everyRow(b.size)
    for (i in from until to) out[i] = if (test[i]) a[i and x] else b[i and y]
}

private fun choose(test: BooleanArray, a: BooleanArray, b: BooleanArray, out: BooleanArray, from: Int, to: Int) {
    val x = everyRow(a.size)
    val y = everyRow(b.size)
    for (i in from until to) out[i] = if (test[i]) a[i and x] else b[i and y]
}

/** What makes a row the index of its value among [size] values: none of its bits for a single one, else all of them. */
private fun everyRow(size: Int): Int = if (size == 1) 0 else -1

/** The nulls of an IF: of its [test], or of the branch it takes; whether there is one. */
private fun chooseNulls(test: BooleanArray, testNulls: BooleanArray?, a: BooleanArray?, b: BooleanArray?, out: BooleanArray, from: Int, to: Int): Boolean {
    var any = false
    for (i in from until to) {
        val x = (testNulls != null && testNulls[i]) || (if (test[i]) a != null && a[i] else b != null && b[i])
        out[i] = x
        any = any or x
    }
    return any
}

/** The codes of an IF: of [a] where the [test] is true, else of [b] after the [size] entries of [a]; -1 where it is null. */
private fun chooseCodes(test: BooleanArray, testNulls: BooleanArray?, a: IntArray?, b: IntArray?, size: Int, out: IntArray, from: Int, to: Int) {
    for (i in from until to) {
        out[i] = when {
            testNulls != null && testNulls[i] -> -1
            test[i] -> if (a == null) 0 else a[i] + 1
            else -> size + if (b == null) 0 else b[i] + 1
        }
    }
}
