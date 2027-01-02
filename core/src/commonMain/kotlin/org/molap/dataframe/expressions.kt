/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.expression.ColumnExpression
import org.molap.expression.DataFrameSchema
import org.molap.expression.Expression
import org.molap.expression.ExpressionParser
import org.molap.expression.ExpressionVisitor
import org.molap.expression.VectorizedExpression
import org.molap.expression.checkTimes

/**
 * The rows for which the [expression] (in the language of [ExpressionParser], e.g. `price > 100 AND city = 'Zurich'`)
 * is true: a view, its rows chosen again when the data frame changes. Evaluated on whole columns at once
 * ([VectorizedExpression]); a row for which the expression cannot be evaluated (a null in a comparison of numbers) is
 * left out.
 *
 * @throws org.molap.expression.ParseException if the expression does not parse, or compares dates or times with a text that is none
 * @throws IllegalArgumentException if it names a column the data frame does not have
 */
fun <R, C, V> DataFrame<R, C, V>.filter(expression: String): DataFrame<R, C, V> {
    val parsed = parseOn(this, expression)
    return filterRows { df -> VectorizedExpression.of(df, parsed).trueRows() }
}

/**
 * The data frame with the [column] computed by the [expression] (in the language of [ExpressionParser], e.g.
 * `price * quantity` or `IF quantity > 10 THEN 'bulk' ELSE 'retail'`): a view, the column computed on whole columns
 * at once when first read and again after a change. Null where the expression cannot be evaluated for a row.
 *
 * @throws org.molap.expression.ParseException if the expression does not parse, or compares dates or times with a text that is none
 * @throws IllegalArgumentException if it names a column the data frame does not have
 */
fun <R, C> DataFrame<R, C, *>.add(column: C, expression: String): DataFrame<R, C, Any?> {
    val parsed = parseOn(this, expression)
    val type = parsed.getType(DataFrameSchema(this))
    return withComputedColumn(column, type) { df -> VectorizedExpression.of(df, parsed).column() }
}

/** The values of the [expression] for every row, as a column (see [add]). */
fun <R, C> DataFrame<R, C, *>.evaluate(expression: String): DataColumn<*> = VectorizedExpression.of(this, parseOn(this, expression)).column()

/** The [expression] parsed, its columns and the texts compared with dates checked against those of the [frame]. */
private fun parseOn(frame: DataFrame<*, *, *>, expression: String): Expression {
    val parsed = ExpressionParser.parse(expression)
    val schema = DataFrameSchema(frame)
    val unknown = ArrayList<String>()
    parsed.visit(object : ExpressionVisitor {
        override fun visitExpression(expression: Expression) {
            if (expression is ColumnExpression && schema.getColumnKey(expression.columnName) == null) unknown.add(expression.columnName)
        }
    })
    require(unknown.isEmpty()) {
        "Unknown column${if (unknown.size > 1) "s" else ""} ${unknown.distinct().joinToString { "'$it'" }} in \"$expression\"; the columns are ${frame.columns().joinToString { "'$it'" }}" +
            quotingHint(unknown, frame.columns().map { it.toString() })
    }
    checkTimes(parsed, expression, schema)
    return parsed
}

/**
 * A hint for the [unknown] names that are columns but for their case: a column named as a word of the language
 * (`when`, `end`, `case`...) where it is read as that word, or written in another case, is quoted, as [quote] does
 * ([Price] in an expression, "Price" in SQL).
 */
internal fun quotingHint(unknown: Collection<String>, columns: List<String>, quote: (String) -> String = { "[$it]" }): String {
    val matches = unknown.distinct().mapNotNull { name -> columns.firstOrNull { it != name && it.equals(name, ignoreCase = true) } }
    return if (matches.isEmpty()) "" else "; quote a column named as a keyword or in another case: ${matches.joinToString { quote(it) }}"
}
