/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.expression

import org.molap.dataframe.ColumnSlice
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DataColumnBuilder
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.WrappedDataFrame
import org.molap.dataframe.columnSlice
import kotlin.reflect.KClass

/**
 * A derived column of a [WrappedDataFrame] whose values are computed by evaluating [expressionString] (written in
 * the language of [ExpressionParser]) on each row. Field references resolve to the columns of the wrapped data frame,
 * including other derived columns.
 *
 * The column class is inferred from the expression. A value is null when the expression cannot be evaluated for a
 * row (e.g. null or mistyped inputs). An expression that does not parse yields null values and a column class of
 * `Any::class`; the error is available from [parseError]. A text that is no date or time, compared with dates or times of the data
 * frame, is an error too, known once the column was read from it: the value is null where a row needs the comparison.
 *
 * @author Luc Girardin
 */
class ExpressionCalculatedColumn<R, C, V>(key: C, expressionString: String) : WrappedDataFrame.AbstractColumn<R, C, V>(),
    WrappedDataFrame.ComputedColumn<R, C, V> {
    override var key: C = key

    override val columnName: String
        get() = key.toString()

    /** The parsed expression, or null if [expressionString] does not parse. */
    var expression: Expression? = null
        private set

    private var syntaxError: ParseException? = null

    /** The error raised when parsing [expressionString], or by a text of it that is no date or time on the columns of the data frame; null if none. */
    val parseError: ParseException?
        get() = syntaxError ?: expression?.let { e ->
            // worked out when asked, not kept: the columns may change
            val s = schema?.schema ?: return null
            try { checkTimes(e, expressionString, s); null } catch (error: ParseException) { error }
        }

    /** The expression source; setting it re-parses the expression. */
    var expressionString: String = expressionString
        set(value) {
            field = value
            parse()
        }

    /** The [schema] of the data frame last read, as it was after so many [changes]. */
    private class Known<R, C, V>(val schema: DataFrameSchema<R, C, V>, val changes: Int)

    private var schema: Known<R, C, V>? = null

    init {
        parse()
    }

    private fun parse() {
        try {
            expression = ExpressionParser.parse(expressionString)
            syntaxError = null
        } catch (e: ParseException) {
            expression = null
            syntaxError = e
        }
    }

    private fun schemaFor(dataFrame: WrappedDataFrame<R, C, V>): DataFrameSchema<R, C, V> {
        val s = schema
        // functions keep types of a schema, which change with the data frame
        if (s != null && s.schema.dataFrame === dataFrame && s.changes == dataFrame.changes) return s.schema
        return newSchema(dataFrame)
    }

    private fun newSchema(dataFrame: WrappedDataFrame<R, C, V>) = DataFrameSchema(dataFrame).also { schema = Known(it, dataFrame.changes) }

    override fun getType(dataFrame: WrappedDataFrame<R, C, V>): KClass<*> {
        val e = expression ?: return Any::class
        // column classes are requested after structural changes: start from a fresh schema
        val s = newSchema(dataFrame)
        return try {
            e.getType(s)
        } catch (t: Throwable) {
            // also covers runaway recursion from expressions referencing their own column
            Any::class
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun getValue(dataFrame: WrappedDataFrame<R, C, V>, r: R): V {
        val e = expression ?: return null as V
        return try {
            e.get(DataFrameTuple(schemaFor(dataFrame), r)) as V
        } catch (t: Throwable) {
            null as V
        }
    }

    override fun toString(): String = key.toString()

    /**
     * The values of every row, evaluated as [getValue] does, but on whole columns at once ([VectorizedExpression]);
     * null for an expression that does not parse or draws random numbers (RAND: kept, its values would no longer
     * change at each read).
     */
    override fun computeColumn(dataFrame: WrappedDataFrame<R, C, V>): DataColumn<*>? {
        val e = expression ?: return null
        if (expressionString.contains("RAND", ignoreCase = true)) return null
        // on whole columns at once, as row by row (VectorizedExpressionTest)
        return VectorizedExpression.of(dataFrame, e).column()
    }
}

/**
 * A [Tuple] of the row at [row] (an address) of the data frame of the [schema], its fields read from the slices of
 * the columns ([columnSlice]) where the data frame gives them, else cell by cell; each field resolved once. Behaves as
 * [DataFrameTuple] (a null read as a number fails as there).
 *
 * @author Luc Girardin
 */
internal class SliceTuple<R, C, V>(override val schema: DataFrameSchema<R, C, V>) : Tuple {
    override var row: Int = 0

    private class Field<C>(val key: C, val slice: ColumnSlice?)

    private val fields = HashMap<String, Field<C>>()

    private fun field(name: String): Field<C> = fields.getOrPut(name) {
        val key = schema.getColumnKey(name) ?: throw IllegalArgumentException("Unknown field: $name")
        Field(key, schema.dataFrame.columnSlice(key))
    }

    override fun get(field: String): Any? {
        val f = field(field)
        val slice = f.slice
        if (slice != null) return slice[row]
        val frame = schema.dataFrame
        return frame.getValueAt(frame.getRowKey(row), f.key)
    }

    override fun getDouble(field: String): Double {
        val slice = field(field).slice
        val column = slice?.column
        if (column is DoubleColumn) {
            val a = slice.address(row)
            if (a >= 0 && !column.isNull(a)) return column.values[a]
        } else if (column is IntColumn) {
            val a = slice.address(row)
            if (a >= 0 && !column.isNull(a)) return column.values[a].toDouble()
        }
        return (get(field) as Number).toDouble()
    }

    override fun getInt(field: String): Int {
        val slice = field(field).slice
        val column = slice?.column
        if (column is IntColumn) {
            val a = slice.address(row)
            if (a >= 0 && !column.isNull(a)) return column.values[a]
        }
        return (get(field) as Number).toInt()
    }
}
