/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.DefaultUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt
import kotlin.reflect.KClass
import org.molap.platform.sharedLazy

/*
 * Columns computed from other columns a whole column at a time: df.addComputed("total") { col("price") * col("qty") }.
 * The columns read as doubles (unboxed where they are held so), the operations applied to blocks of rows (each operation
 * of a block into a buffer that stays in the cache), in chunks in parallel; a row null if a column it reads is null
 * there. The result is a view that keeps the computed column until its source changes. For anything these expressions cannot say, add(column) { row -> ... } computes a value per row.
 */

/**
 * A function of a double, called without boxing (a lambda of `(Double) -> Double` boxes its argument and result).
 *
 * @author Luc Girardin
 */
fun interface DoubleUnaryOperator {
    /** The result for [x]. */
    fun apply(x: Double): Double
}

/**
 * A condition on a double, tested without boxing (see [Update.whereDouble]).
 *
 * @author Luc Girardin
 */
fun interface DoublePredicate {
    /** Whether the [value] is accepted. */
    fun test(value: Double): Boolean
}

/**
 * A function of two doubles, called without boxing.
 *
 * @author Luc Girardin
 */
fun interface DoubleBinaryOperator {
    /** The result for [x] and [y]. */
    fun apply(x: Double, y: Double): Double
}

/**
 * A number computed from columns, for every row at once (see [addComputed]).
 *
 * @author Luc Girardin
 */
abstract class NumberExpression<C> internal constructor() {
    /** The columns it reads. */
    internal abstract val columns: Set<C>

    /** Its values (NaN where null) a block of rows after the other, from the [inputs] (the columns read): for one thread. */
    internal abstract fun blocks(inputs: Map<C, NumberInput>): NumberBlocks

    /** The sum of this number and the [other], in each row. */
    operator fun plus(other: NumberExpression<C>): NumberExpression<C> = Binary(this, other, Binary.PLUS)
    /** This number less the [other], in each row. */
    operator fun minus(other: NumberExpression<C>): NumberExpression<C> = Binary(this, other, Binary.MINUS)
    /** The product of this number and the [other], in each row. */
    operator fun times(other: NumberExpression<C>): NumberExpression<C> = Binary(this, other, Binary.TIMES)
    /** This number divided by the [other], in each row. */
    operator fun div(other: NumberExpression<C>): NumberExpression<C> = Binary(this, other, Binary.DIV)
    /** The remainder of this number divided by the [other], in each row. */
    operator fun rem(other: NumberExpression<C>): NumberExpression<C> = Binary(this, other, Binary.REM)
    /** The sum of this number and [x], in each row. */
    operator fun plus(x: Double): NumberExpression<C> = Binary(this, Constant(x), Binary.PLUS)
    /** This number less [x], in each row. */
    operator fun minus(x: Double): NumberExpression<C> = Binary(this, Constant(x), Binary.MINUS)
    /** This number times [x], in each row. */
    operator fun times(x: Double): NumberExpression<C> = Binary(this, Constant(x), Binary.TIMES)
    /** This number divided by [x], in each row. */
    operator fun div(x: Double): NumberExpression<C> = Binary(this, Constant(x), Binary.DIV)
    /** The remainder of this number divided by [x], in each row. */
    operator fun rem(x: Double): NumberExpression<C> = Binary(this, Constant(x), Binary.REM)
    /** This number with the opposite sign, in each row. */
    operator fun unaryMinus(): NumberExpression<C> = Map1(this) { -it }

    /** This number raised to the power [x]. */
    fun pow(x: Double): NumberExpression<C> = Map1(this) { it.pow(x) }

    /** This number raised to the power [other]. */
    fun pow(other: NumberExpression<C>): NumberExpression<C> = Binary(this, other, Binary.OTHER) { a, b -> a.pow(b) }

    /** The numbers of the [column]. */
    internal class Column<C>(val column: C) : NumberExpression<C>() {
        override val columns: Set<C> = setOf(column)
        override fun blocks(inputs: Map<C, NumberInput>): NumberBlocks = inputs.getValue(column).blocks()
    }

    /** The same [value] in every row. */
    internal class Constant<C>(val value: Double) : NumberExpression<C>() {
        override val columns: Set<C> = emptySet()
        override fun blocks(inputs: Map<C, NumberInput>): NumberBlocks = object : NumberBlocks() {
            override fun compute(from: Int, n: Int, into: DoubleArray, offset: Int) = into.fill(value, offset, offset + n)
        }
    }

    /** The function [f] of the values of the [operand]. */
    internal class Map1<C>(val operand: NumberExpression<C>, val f: DoubleUnaryOperator) : NumberExpression<C>() {
        override val columns: Set<C> get() = operand.columns
        override fun blocks(inputs: Map<C, NumberInput>): NumberBlocks {
            val x = operand.blocks(inputs)
            val f = f
            return object : NumberBlocks() {
                override fun compute(from: Int, n: Int, into: DoubleArray, offset: Int) {
                    x.read(from, n)
                    val values = x.values
                    val at = x.at
                    inBlocks(0, n, ROWS_BLOCK, { a, b -> for (i in a until b) into[offset + i] = f.apply(values[at + i]) }, f)
                }
            }
        }
    }

    /**
     * Two operands combined by the operator [op] (a loop of its own for each arithmetic operator, a constant operand
     * read once), or by [f] for [OTHER].
     */
    internal class Binary<C>(
        val left: NumberExpression<C>,
        val right: NumberExpression<C>,
        val op: Int,
        val f: DoubleBinaryOperator? = null,
    ) : NumberExpression<C>() {
        override val columns: Set<C> get() = left.columns + right.columns
        override fun blocks(inputs: Map<C, NumberInput>): NumberBlocks {
            if (right is Constant) {
                val x = left.blocks(inputs)
                val c = right.value
                return object : NumberBlocks() {
                    override fun compute(from: Int, n: Int, into: DoubleArray, offset: Int) {
                        x.read(from, n)
                        val xs = x.values
                        val xAt = x.at
                        when (op) {
                            PLUS -> each(n, into, offset) { i -> xs[xAt + i] + c }
                            MINUS -> each(n, into, offset) { i -> xs[xAt + i] - c }
                            TIMES -> each(n, into, offset) { i -> xs[xAt + i] * c }
                            DIV -> each(n, into, offset) { i -> xs[xAt + i] / c }
                            REM -> each(n, into, offset) { i -> xs[xAt + i] % c }
                            else -> { val f = f!!; inBlocks(0, n, ROWS_BLOCK, { a, b -> for (i in a until b) into[offset + i] = f.apply(xs[xAt + i], c) }, f) }
                        }
                    }
                }
            }
            if (left is Constant) {
                val c = left.value
                val y = right.blocks(inputs)
                return object : NumberBlocks() {
                    override fun compute(from: Int, n: Int, into: DoubleArray, offset: Int) {
                        y.read(from, n)
                        val ys = y.values
                        val yAt = y.at
                        when (op) {
                            PLUS -> each(n, into, offset) { i -> c + ys[yAt + i] }
                            MINUS -> each(n, into, offset) { i -> c - ys[yAt + i] }
                            TIMES -> each(n, into, offset) { i -> c * ys[yAt + i] }
                            DIV -> each(n, into, offset) { i -> c / ys[yAt + i] }
                            REM -> each(n, into, offset) { i -> c % ys[yAt + i] }
                            else -> { val f = f!!; inBlocks(0, n, ROWS_BLOCK, { a, b -> for (i in a until b) into[offset + i] = f.apply(c, ys[yAt + i]) }, f) }
                        }
                    }
                }
            }
            val x = left.blocks(inputs)
            val y = right.blocks(inputs)
            return object : NumberBlocks() {
                override fun compute(from: Int, n: Int, into: DoubleArray, offset: Int) {
                    x.read(from, n)
                    val xs = x.values
                    val xAt = x.at
                    y.read(from, n)
                    val ys = y.values
                    val yAt = y.at
                    when (op) {
                        PLUS -> each(n, into, offset) { i -> xs[xAt + i] + ys[yAt + i] }
                        MINUS -> each(n, into, offset) { i -> xs[xAt + i] - ys[yAt + i] }
                        TIMES -> each(n, into, offset) { i -> xs[xAt + i] * ys[yAt + i] }
                        DIV -> each(n, into, offset) { i -> xs[xAt + i] / ys[yAt + i] }
                        REM -> each(n, into, offset) { i -> xs[xAt + i] % ys[yAt + i] }
                        else -> { val f = f!!; inBlocks(0, n, ROWS_BLOCK, { a, b -> for (i in a until b) into[offset + i] = f.apply(xs[xAt + i], ys[yAt + i]) }, f) }
                    }
                }
            }
        }

        /** The [n] values of a block into [into] from [offset] on: a loop of its own for each operator. */
        private inline fun each(n: Int, into: DoubleArray, offset: Int, crossinline value: (i: Int) -> Double) =
            inBlocks(0, n) { a, b -> for (i in a until b) into[offset + i] = value(i) }

        companion object {
            const val PLUS = 0
            const val MINUS = 1
            const val TIMES = 2
            const val DIV = 3
            const val REM = 4
            const val OTHER = 5
        }
    }
}

/**
 * The values of an expression a block of rows after the other: those of the block last read in [values] from [at] on.
 *
 * @author Luc Girardin
 */
internal abstract class NumberBlocks {
    var values: DoubleArray = EMPTY
        protected set
    var at: Int = 0
        protected set

    /** Computes the values of the [n] rows from [from] into [into] from [offset] on. */
    abstract fun compute(from: Int, n: Int, into: DoubleArray, offset: Int)

    /** Reads the [n] rows from [from] ([ROWS_BLOCK] at most) into a buffer of its own. */
    open fun read(from: Int, n: Int) {
        if (values.size < n) values = DoubleArray(n)
        compute(from, n, values, 0)
    }

    private companion object {
        val EMPTY = DoubleArray(0)
    }
}

/**
 * A column an expression reads: as an array of doubles, or a column of ints or longs without nulls, read a block at a time.
 *
 * @author Luc Girardin
 */
internal class NumberInput private constructor(private val doubles: DoubleArray?, private val ints: IntArray?, private val longs: LongArray?) {
    fun blocks(): NumberBlocks = object : NumberBlocks() {
        override fun read(from: Int, n: Int) {
            if (doubles == null) return super.read(from, n)
            // where they are, not changed
            values = doubles
            at = from
        }

        override fun compute(from: Int, n: Int, into: DoubleArray, offset: Int) {
            when {
                doubles != null -> doubles.copyInto(into, offset, from, from + n)
                ints != null -> inBlocks(0, n) { a, b -> toDoubles(ints, from + a, from + b, into, offset + a) }
                else -> { val longs = longs!!; inBlocks(0, n) { a, b -> toDoubles(longs, from + a, from + b, into, offset + a) } }
            }
        }
    }

    companion object {
        /** The [column] of [df] to read, and where it is null (null if nowhere). */
        fun <C> of(df: DataFrame<*, C, *>, column: C): Pair<NumberInput, BooleanArray?> {
            val slice = df.columnSlice(column)
            if (slice != null && slice.addresses == null) {
                val c = slice.column
                if (c is IntColumn && c.nulls == null) return NumberInput(null, c.values, null) to null
                if (c is LongColumn && c.nulls == null) return NumberInput(null, null, c.values) to null
            }
            val (values, nulls) = df.doublesOf(column, share = true)
            return NumberInput(values, null, null) to nulls
        }
    }
}

/**
 * The terms of the expressions of [addComputed]: the columns, constants and functions.
 *
 * @author Luc Girardin
 */
class ComputedColumns<C> internal constructor() {
    /** The numbers of the [column] (a row null where it is null or not a number). */
    fun col(column: C): NumberExpression<C> = NumberExpression.Column(column)

    /** The same [value] in every row. */
    fun lit(value: Double): NumberExpression<C> = NumberExpression.Constant(value)

    /** The sum of this number and [e], in each row. */
    operator fun Double.plus(e: NumberExpression<C>): NumberExpression<C> = lit(this) + e
    /** This number less [e], in each row. */
    operator fun Double.minus(e: NumberExpression<C>): NumberExpression<C> = lit(this) - e
    /** This number times [e], in each row. */
    operator fun Double.times(e: NumberExpression<C>): NumberExpression<C> = lit(this) * e
    /** This number divided by [e], in each row. */
    operator fun Double.div(e: NumberExpression<C>): NumberExpression<C> = lit(this) / e

    /** The absolute value of [e], in each row. */
    fun abs(e: NumberExpression<C>): NumberExpression<C> = NumberExpression.Map1(e) { abs(it) }
    /** The square root of [e], in each row. */
    fun sqrt(e: NumberExpression<C>): NumberExpression<C> = NumberExpression.Map1(e) { sqrt(it) }
    /** The natural logarithm of [e], in each row. */
    fun ln(e: NumberExpression<C>): NumberExpression<C> = NumberExpression.Map1(e) { ln(it) }
    /** The exponential of [e], in each row. */
    fun exp(e: NumberExpression<C>): NumberExpression<C> = NumberExpression.Map1(e) { exp(it) }
    /** The integer closest to [e] in each row, the even one of two as close. */
    fun round(e: NumberExpression<C>): NumberExpression<C> = NumberExpression.Map1(e) { round(it) }
    /** The lesser of [a] and [b], in each row. */
    fun min(a: NumberExpression<C>, b: NumberExpression<C>): NumberExpression<C> = NumberExpression.Binary(a, b, NumberExpression.Binary.OTHER) { x, y -> minOf(x, y) }
    /** The greater of [a] and [b], in each row. */
    fun max(a: NumberExpression<C>, b: NumberExpression<C>): NumberExpression<C> = NumberExpression.Binary(a, b, NumberExpression.Binary.OTHER) { x, y -> maxOf(x, y) }
}

/**
 * A column of doubles added at the end (or replacing the column of that key), computed from other columns by the
 * [expression] for every row at once: `df.addComputed("total") { col("price") * col("qty") * 1.1 }`. A row is null
 * where a column the expression reads is null (or not a number). Computed when first read, then kept until the data
 * frame changes.
 */
fun <R, C> DataFrame<R, C, *>.addComputed(column: C, expression: ComputedColumns<C>.() -> NumberExpression<C>): DataFrame<R, C, Any?> {
    val e = ComputedColumns<C>().expression()
    for (c in e.columns) require(columnIndex.contains(c)) { "No column $c" }
    return ComputedColumnDataFrame(this, column, Double::class) { source ->
        val n = source.rowCount
        val inputs = HashMap<C, NumberInput>()
        var nulls: BooleanArray? = null
        for (c in e.columns) {
            val (values, missing) = NumberInput.of(source, c)
            inputs[c] = values
            if (missing != null) {
                val all = nulls ?: BooleanArray(n).also { nulls = it }
                for (i in 0 until n) if (missing[i]) all[i] = true
            }
        }
        val result = DoubleArray(n)
        overBlocks(n, doubleChunks(n)) { _, from, to ->
            val blocks = e.blocks(inputs)
            var i = from
            while (i < to) {
                val rows = minOf(ROWS_BLOCK, to - i)
                blocks.compute(i, rows, result, i)
                i += rows
            }
        }
        DoubleColumn(result, nulls?.let { flagMask(it) })
    }
}

/**
 * A column [column] of the class [type] added at the end (or replacing the column of that key), its values computed
 * for all the rows at once by [compute] from the data frame (a column of its row count), when first read, then again
 * after any change of the data frame. For the operations that need the whole column (cumulative sums, ranks).
 */
fun <R, C> DataFrame<R, C, *>.withComputedColumn(column: C, type: KClass<*>, compute: (DataFrame<R, C, *>) -> DataColumn<*>): DataFrame<R, C, Any?> =
    ComputedColumnDataFrame(this, column, type, compute)

/**
 * The values of a column of the data frame as doubles, NaN where null, and where they are null. With [share], the
 * array of the column itself when it is one of doubles without nulls, read in order (not to be changed then).
 */
internal fun <C> DataFrame<*, C, *>.doublesOf(column: C, share: Boolean = false): Pair<DoubleArray, BooleanArray?> {
    val n = rowCount
    val slice = columnSlice(column)
    val c = slice?.column
    if (share && c is DoubleColumn && slice.addresses == null && c.nulls == null && c.values.size == n) return c.values to null
    val values = DoubleArray(n)
    var nulls: BooleanArray? = null
    if (slice != null && slice.readDoubles(values)) {
        // the nulls from the mask of the column, not a row at a time, where it has none
        val a = slice.addresses
        val unmasked = a == null && when (c) {
            is DoubleColumn -> c.nulls == null
            is IntColumn -> c.nulls == null
            is LongColumn -> c.nulls == null
            else -> false
        }
        if (!unmasked) for (i in 0 until n) if (slice.isNull(i)) (nulls ?: BooleanArray(n).also { nulls = it })[i] = true
    } else {
        val all = readValues(column)
        for (i in 0 until n) {
            val v = all[i]
            if (v is Number) values[i] = v.toDouble() else { values[i] = Double.NaN; (nulls ?: BooleanArray(n).also { nulls = it })[i] = true }
        }
    }
    return values to nulls
}

private class ComputedColumnDataFrame<R, C>(
    private val source: DataFrame<R, C, *>,
    private val column: C,
    private val type: KClass<*>,
    private val compute: (DataFrame<R, C, *>) -> DataColumn<*>,
) : DerivedDataFrame<R, C, ComputedColumnDataFrame.Layout<C>>(listOf(source)), SlicedDataFrame<C>, ColumnarDataFrame<C> {
    /** The columns, and the values of the computed one, computed when they are first read. */
    class Layout<C>(val columns: UniqueIndex<C>, compute: () -> DataColumn<*>) {
        val values: DataColumn<*> by sharedLazy(compute)
    }

    override val holdsValues: Boolean get() = true
    override val sameRows: Boolean get() = true

    override fun computeLayout(): Layout<C> = Layout(DefaultUniqueIndex((source.columns().filter { it != column } + column).toMutableList())) {
        compute(source).also { require(it.size == source.rowCount) { "${it.size} values computed for ${source.rowCount} rows" } }
    }

    override val rowIndex: UniqueIndex<R> get() = source.rowIndex
    override val columnIndex: UniqueIndex<C> get() = layout.columns
    override fun getRowClass(row: R): KClass<*>? = source.getRowClass(row)
    override fun getColumnClass(column: C): KClass<*> = if (column == this.column) type else source.getColumnClass(column)
    override fun getColumnName(column: C): String? = if (column == this.column) column?.toString() else source.getColumnName(column)

    override fun getValueAt(row: R, column: C): Any? {
        if (column != this.column) return source.getValueAt(row, column)
        val address = source.getRowAddress(row)
        return if (address < 0) null else layout.values[address]
    }

    override fun columnSlice(column: C): ColumnSlice? =
        if (column == this.column) ColumnSlice(layout.values, null) else source.columnSlice(column)

    override fun readColumn(column: C, from: Int, to: Int, into: Array<Any?>): Boolean {
        val slice = columnSlice(column) ?: return false
        for (i in from until to) into[i - from] = slice[i]
        return true
    }
}
