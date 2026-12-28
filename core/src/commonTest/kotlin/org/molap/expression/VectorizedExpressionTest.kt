/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.expression

import org.molap.dataframe.AbstractDataFrame
import org.molap.dataframe.DataColumnBuilder
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.ParallelGroups
import org.molap.dataframe.add
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.doubleColumnOf
import org.molap.dataframe.filter
import org.molap.dataframe.head
import org.molap.dataframe.intColumnOf
import org.molap.dataframe.readValues
import org.molap.dataframe.sortBy
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The expressions evaluated on whole columns give what they give row by row. */
class VectorizedExpressionTest {
    private val n = 600
    private val random = Random(7)
    private val frame = columnStoreOf(
        "d" to dataColumnOf(Double::class, List(n) {
            when (random.nextInt(12)) {
                0 -> null
                1 -> Double.NaN
                2 -> -0.0
                3 -> 0.0
                else -> random.nextInt(-20, 20) / 4.0
            }
        }),
        "e" to dataColumnOf(Double::class, List(n) { random.nextInt(-8, 8) / 2.0 }),
        "i" to dataColumnOf(Int::class, List(n) { if (random.nextInt(10) == 0) null else random.nextInt(-5, 5) }),
        "j" to dataColumnOf(Int::class, List(n) { random.nextInt(-3, 4) }),
        "l" to dataColumnOf(Long::class, List(n) { if (random.nextInt(10) == 0) null else random.nextLong(-1000, 1000) }),
        "b" to dataColumnOf(Boolean::class, List(n) { if (random.nextInt(10) == 0) null else random.nextBoolean() }),
        "s" to dataColumnOf(String::class, List(n) { if (random.nextInt(10) == 0) null else "v${random.nextInt(12)}" }),
        "t" to dataColumnOf(String::class, List(n) { "w${random.nextInt(n)}" }),
    )

    private val expressions = listOf(
        "d", "i", "l", "b", "s",
        "d + e", "d - i", "d * 2", "d / e", "d ^ 2", "d % 3", "-d",
        "i + j", "i - j", "i * j", "i / j", "i % j", "i ^ 2", "i + 1.5", "i + l", "l / j", "l % j", "l * 3",
        "2 * d", "2.5 - i", "10 / d", "d * i", "j * 2.5", "2.5 * 1.5", "d % e", "d ^ e", "i * j * 0.5", "i / j * 0.5", "i / (j + 10) * 1.5", "l / 3 * 1.0", "l % 7 + 0.5", "-i * 0.5", "i / j > 0.3", "l / 3 > 100.5", "MAX(i / 2, -1) * 0.5", "IF d > 0 THEN i / 2 ELSE 0.5",
        "i * 3", "i - 1", "i / 2", "i % 4", "i / 0", "i % 0", "i ^ 3", "3 * i", "i / (j + 10)", "i % (j + 10)",
        "l + 5", "l - 2", "l / 3", "l % 7", "l / 0", "l % 0", "l ^ 2", "3 * l", "l / (j + 10)", "l % (j + 10)", "l * i",
        "d > 1", "d >= 0", "d < e", "d <= -0.0", "d = 0", "d != 0", "d = 0.0", "i > j", "i = 2", "l > 100", "i < 2.5",
        "d > 0.5", "0.5 < d", "1 > d", "d >= 1.25", "d <= 1.25", "d != 1.5", "d = 1.5", "d < 0", "d >= 0.0", "0 <= d", "0.0 = d",
        "d >= e", "d = e", "d != e", "d > d", "d = d", "d > 0.0 / 0.0", "d = 0.0 / 0.0", "d < 0.0 / 0.0", "d > -0.0", "d >= -0.0",
        "d < i", "i >= 2", "2 <= i", "i != 3", "l != 7", "5 > l", "l <= i", "l >= 5.5", "i = 2.0",
        "d > 1 AND i < 3", "d > 1 OR i < 3", "NOT (d > 1)", "d > 1 XOR i < 3", "b", "NOT b", "b AND d > 0", "b OR i = 1",
        "d > 1 AND i < 3 OR s = 'v3'", "(d > 1 OR i < 3) AND NOT b",
        "s = 'v3'", "s != 'v3'", "s = NULL", "s > 'v5'", "s = 'v3' OR s = 'v7'", "t = 'w3'", "t > 'w5'",
        "IF d > 0 THEN d ELSE 0", "IF i > 0 THEN i ELSE j", "IF b THEN 'yes' ELSE 'no'", "IF s = 'v1' THEN 1 ELSE 2.5",
        "IF i > 0 THEN i ELSE 0.5", "IF d > 0 THEN d > 2 ELSE i > 1",
        "SQRT(ABS(d)) + 1", "MAX(i, j) * 2", "UPPER(s)", "s + '!'", "i + s", "LENGTH(t) > 3", "ROUND(d * 10) / 10",
        "d > 1 AND SQRT(ABS(e)) > 1", "TRUE", "FALSE", "1 + 2", "NULL", "'x'",
        "i IN (1, 2, 3)", "i NOT IN (1, 2)", "d IN (0.5, 1.0, -0.0)", "l IN (5, 7)", "s IN ('v1', 'v2')", "s NOT IN ('v1')",
        "d BETWEEN 0 AND 2", "i NOT BETWEEN -1 AND 1", "s IS NULL", "d IS NOT NULL", "d + i IS NULL", "b IS NULL",
        "s LIKE 'v1%'", "s NOT LIKE '%3'", "t ILIKE 'W1_'", "t LIKE 'w_'",
        "CASE WHEN d > 1 THEN 'big' WHEN d > 0 THEN 'small' ELSE 'none' END", "CASE WHEN i > 0 THEN i END",
        "CASE s WHEN 'v1' THEN 1 WHEN 'v2' THEN 2 ELSE 0 END", "CASE WHEN b THEN d * 2 ELSE e END",
        "TRIM(' ' + s + ' ')", "CONTAINS(t, '1')", "COALESCE(d, e)", "COALESCE(s, 'none')", "NULLIF(i, 0)",
        "CLIP(d, -1, 1)", "REGEXP_EXTRACT(t, 'w([0-9])', 1)", "SPLIT_PART(t, 'w', 2)", "STARTS_WITH(s, 'v1') OR i IS NULL",
        "CASE WHEN s = 'v1' THEN 'a' WHEN i > 0 THEN s END", "IF b THEN s ELSE t", "IF b THEN s ELSE 'v1'", "IF b THEN UPPER(s) ELSE 'V1'",
        "IF i > 0 THEN (IF d > 0 THEN 'x' ELSE s) ELSE UPPER(s)", "IF b THEN l ELSE 3L", "IF b THEN b ELSE TRUE", "IF b THEN 1 ELSE 2",
        "IF d > 0 THEN NULL ELSE s", "(IF b THEN s ELSE 'v1') IS NULL", "(IF b THEN s ELSE 'v1') = 'v1'", "LENGTH(IF b THEN s ELSE 'none')",
        "NULL IS NULL", "'x' IS NOT NULL", "s IS NOT NULL", "IF s = 'v1' THEN d ELSE i", "LENGTH(s)", "LENGTH(s) / 2.0", "SUBSTRING(s, 0, 1)",
        // SQL's logic of three values, as SqlTranslator writes it
        "IS_TRUE(b)", "IS_FALSE(b)", "IS_TRUE(i)", "IS_FALSE(d)", "IS_TRUE(s)", "IS_FALSE(d > 1)", "IS_TRUE(COALESCE(b, i > 1))",
        "__LOGIC_AND(b, d > 1)", "__LOGIC_OR(b, i > 1, s = 'v1')", "__LOGIC_NOT(b)", "__LOGIC_NOT(i > 1)", "__LOGIC_AND(b)", "__LOGIC_OR(i, d)",
        "__LOGIC_NOT(__LOGIC_OR(__LOGIC_AND(b, i > 0), __LOGIC_COMPARE(d, e, '<')))", "__LOGIC_AND(__LOGIC_COMPARE(s, t, '<'), TRUE)",
        "__LOGIC_COMPARE(d, e, '=')", "__LOGIC_COMPARE(d, 0, '=')", "__LOGIC_COMPARE(d, 0.0, '>=')", "__LOGIC_COMPARE(i, j, '<>')", "__LOGIC_COMPARE(3, i, '<')",
        "__LOGIC_COMPARE(l, i, '<=')", "__LOGIC_COMPARE(l, d, '>')", "__LOGIC_COMPARE(i / j, 1, '<>')", "__LOGIC_COMPARE(d + i, e * 2, '>')",
        "__LOGIC_COMPARE(CASE WHEN i > 1 THEN d ELSE i END, 1, '>')", "__LOGIC_COMPARE(CASE WHEN i > 1 THEN NULL ELSE i END, 1, '=')",
        "__LOGIC_COMPARE(TO_NUMBER(i), 2, '=')", "__LOGIC_COMPARE(s, 'v3', '=')", "__LOGIC_COMPARE(b, d > 1, '<>')", "__LOGIC_COMPARE(NULL, i, '=')",
        "__LOGIC_BETWEEN(i, j, 2)", "__LOGIC_BETWEEN(d, e, i)", "__LOGIC_BETWEEN(s, 'v1', t)", "__LOGIC_IN(i, j, 2, NULL)", "__LOGIC_IN(d, e, i)", "__LOGIC_IN(s, t, 'v1')",
        // of the row as well as of the only column, of few distinct values
        "ROW()", "LENGTH(s) + ROW()", "CONCAT(s, ROW())", "ROW() > 100 AND s = 'v3'",
    )

    /** The values of the [expression] row by row, as the calculated columns of the applications compute them. */
    private fun rowByRow(df: DataFrame<Int, String, *>, expression: String): List<Any?> {
        val e = ExpressionParser.parse(expression)
        val schema = DataFrameSchema(df)
        return (0 until df.rowCount).map { r ->
            try {
                e.get(DataFrameTuple(schema, df.getRowKey(r)))
            } catch (t: Throwable) {
                null
            }
        }
    }

    private fun predicateRowByRow(df: DataFrame<Int, String, *>, expression: String): List<Int> {
        val e = ExpressionParser.parse(expression)
        val schema = DataFrameSchema(df)
        return (0 until df.rowCount).filter { r ->
            try {
                e.getBoolean(DataFrameTuple(schema, df.getRowKey(r)))
            } catch (t: Throwable) {
                false
            }
        }
    }

    /** Equal, doubles compared by their bits as compareTo does (NaN equal to NaN, -0.0 not equal to 0.0). */
    private fun same(a: Any?, b: Any?): Boolean = when {
        a is Double && b is Double -> a.compareTo(b) == 0
        a is Number && b is Number && a::class != b::class -> false
        else -> a == b
    }

    @Test
    fun valuesAsRowByRow() {
        for (df in listOf(frame, rowWise(frame), frame.sortBy("t"))) {
            for (expression in expressions) {
                val expected = rowByRow(df, expression)
                val actual = VectorizedExpression.of(df, expression).column().toList()
                for (r in 0 until df.rowCount) {
                    if (!same(expected[r], actual[r])) {
                        throw AssertionError("$expression at row $r: expected ${expected[r]} (${expected[r]?.let { it::class.simpleName }}), was ${actual[r]} (${actual[r]?.let { it::class.simpleName }})")
                    }
                }
            }
        }
    }

    @Test
    fun rowsAsRowByRow() {
        val predicates = expressions.filter { ExpressionParser.parse(it) is Predicate || it in listOf("b", "d") }
        for (df in listOf(frame, rowWise(frame), frame.sortBy("t"))) {
            for (expression in predicates) {
                val e = ExpressionParser.parse(expression)
                if (e.getType(DataFrameSchema(df)) != Boolean::class) continue
                assertEquals(predicateRowByRow(df, expression), VectorizedExpression.of(df, expression).trueRows().toList(), expression)
            }
        }
    }

    /** An expression made before a row is added to the view it is of: still that of the rows there were. */
    @Test
    fun ofTheRowsThereWere() {
        val source = MutableColumnStoreDataFrame(columnStoreOf("x" to intColumnOf(1, 1, -1), "d" to doubleColumnOf(1.0, 2.0, 3.0)))
        val expression = VectorizedExpression.of(source.filter("x > 0"), "IF x > 0 THEN d ELSE 0.5")
        source.setValueAt(2, "x", 1)
        assertEquals(listOf<Any?>(1.0, 2.0), expression.column().toList())
    }

    /** Texts coded without reading them for each row: the column that its builder makes of the texts of the rows. */
    @Test
    fun textsAreTheColumnOfTheBuilder() {
        val texts = listOf(
            "s", "t", "UPPER(s)", "SUBSTRING(s, 0, 1)", "'x'", "NULL + 's'", "IF b THEN 'yes' ELSE 'no'", "IF b THEN s ELSE t", "IF b THEN UPPER(s) ELSE 'V1'",
            "CASE WHEN d > 1 THEN 'big' WHEN d > 0 THEN 'small' END", "CASE WHEN d > 1 THEN s WHEN i > 0 THEN 'v1' ELSE LOWER(s) END",
        )
        for (rows in listOf(0, 1, 2, 5, n)) {
            val df = frame.head(rows)
            for (part in listOf(df, df.sortBy("t"))) for (expression in texts) for (force in listOf(false, true)) {
                val builder = DataColumnBuilder(String::class, rows, lenient = true)
                for (x in rowByRow(part, expression)) builder.add(x)
                val expected = builder.build()
                ParallelGroups.forced = force
                val actual = try { VectorizedExpression.of(part, expression).column() } finally { ParallelGroups.forced = false }
                val what = "$expression of $rows rows"
                assertEquals(expected.toList(), actual.toList(), what)
                assertEquals(expected::class, actual::class, what)
                if (expected is DictionaryColumn<*>) {
                    assertEquals(expected.dictionary, (actual as DictionaryColumn<*>).dictionary, what)
                    assertContentEquals(expected.codes, actual.codes, what)
                }
            }
        }
    }

    /** As [valuesAsRowByRow] and [rowsAsRowByRow], with the comparisons and the rows computed in chunks (as over the processors). */
    @Test
    fun inChunksAsRowByRow() {
        ParallelGroups.forced = true
        try {
            valuesAsRowByRow()
            rowsAsRowByRow()
        } finally {
            ParallelGroups.forced = false
        }
    }

    @Test
    fun filterAndAdd() {
        val df = columnStoreOf(
            "city" to dataColumnOf("Zurich", "Bern", "Geneva", "Zurich"),
            "price" to dataColumnOf(Double::class, listOf(120.0, 80.0, null, 200.0)),
            "quantity" to dataColumnOf(3, 1, 4, 1),
        )
        val zurich = df.filter("city = 'Zurich' AND price > 100")
        assertEquals(listOf(120.0, 200.0), zurich.readValues("price").toList())
        val total = df.add("total", "price * quantity")
        assertEquals(listOf(360.0, 80.0, null, 200.0), total.readValues("total").toList())
        assertEquals(Double::class, total.getColumnClass("total"))
        val kind = df.add("kind", "IF quantity > 2 THEN 'bulk' ELSE 'retail'")
        assertEquals(listOf("bulk", "retail", "bulk", "retail"), kind.readValues("kind").toList())
        assertFailsWith<IllegalArgumentException> { df.filter("cost > 3") }
        assertFailsWith<ParseException> { df.filter("price >") }
    }

    @Test
    fun keywordColumnsQuoted() {
        val df = columnStoreOf("when" to dataColumnOf(1, 2, 3), "Price" to dataColumnOf(4.0, 5.0, 6.0))
        // a word of the language is a column where it can only be one
        assertEquals(2, df.filter("when > 1").rowCount)
        assertEquals(2, df.filter("[when] > 1").rowCount)
        // a column in another case: quoted with brackets, as written ("Price" is a text)
        val e = assertFailsWith<IllegalArgumentException> { df.filter("price > 4") }
        assertTrue(e.message!!.contains("quote") && e.message!!.contains("[Price]"), e.message)
    }

    @Test
    fun sqlForms() {
        val df = columnStoreOf(
            "city" to dataColumnOf("Zurich", "Bern", null, "Basel"),
            "price" to dataColumnOf(Double::class, listOf(120.0, 80.0, null, 15.0)),
            "end" to dataColumnOf(1, 2, 3, 4),
            "case" to dataColumnOf(10, 20, 30, 40),
            "day" to dataColumnOf("2026-01-15", "2026-05-31", "2025-12-31T23:30", "2026-02-28"),
        )
        assertEquals(listOf(120.0, 15.0), df.filter("city IN ('Zurich', 'Basel')").readValues("price").toList())
        assertEquals(listOf(80.0), df.filter("price BETWEEN 50 AND 100").readValues("price").toList())
        assertEquals(listOf(3), df.filter("city IS NULL").readValues("end").toList())
        assertEquals(listOf("Basel", "Bern"), df.filter("city LIKE 'B%'").readValues("city").toList().sortedBy { it.toString() })
        assertEquals(listOf("high", "low", null, "low"), df.add("level", "CASE WHEN price > 100 THEN 'high' WHEN price > 0 THEN 'low' END").readValues("level").toList())
        // fields named as the new words stay fields where no operator is expected
        assertEquals(listOf(3, 4), df.filter("end > 2").readValues("end").toList())
        assertEquals(listOf(11, 22, 33, 44), df.add("x", "case + end").readValues("x").toList())
        assertEquals(listOf(2, 3), df.filter("end IN (2, 3)").readValues("end").toList())
        // dates and times
        assertEquals(listOf(1, 5, 12, 2), df.add("m", "MONTH(day)").readValues("m").toList())
        assertEquals(listOf(1, 2, 4, 1), df.add("q", "QUARTER(day)").readValues("q").toList())
        assertEquals(listOf("2026-01-01", "2026-05-01", "2025-12-01T00:00", "2026-02-01"), df.add("t", "DATE_TRUNC('month', day)").readValues("t").toList())
        assertEquals(listOf(4L, 0L, 5L, 3L), df.add("d", "DATE_DIFF('month', day, '2026-05-31')").readValues("d").toList())
        assertEquals(listOf(3, 22, 1, 9), df.add("w", "WEEK(day)").readValues("w").toList())
        assertFailsWith<ParseException> { df.filter("city IN ()") }
        assertFailsWith<ParseException> { df.filter("CASE WHEN price > 1 THEN 1") }
    }

    private fun <C> rowWise(df: DataFrame<Int, C, *>): DataFrame<Int, C, Any?> {
        val columns = df.columns().toList()
        val rows = (0 until df.rowCount).map { r -> columns.map { df.getValueAt(df.getRowKey(r), it) } }
        return object : AbstractDataFrame<Int, C, Any?>() {
            override val rowIndex = org.molap.index.IntegerRangeUniqueIndex(0, rows.size - 1)
            override val columnIndex = df.columnIndex
            override fun getRowClass(row: Int) = null
            override fun getColumnClass(column: C) = df.getColumnClass(column)
            override fun getValueAt(row: Int, column: C): Any? = rows[row][columns.indexOf(column)]
        }
    }
}
