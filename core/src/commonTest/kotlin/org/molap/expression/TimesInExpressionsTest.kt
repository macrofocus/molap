/*
 * Copyright (c) 2027 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.expression

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import org.molap.dataframe.AppendableDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.WrappedDataFrame
import org.molap.dataframe.add
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.evaluate
import org.molap.dataframe.filter
import org.molap.sql.SqlContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Times of different classes compared in the expressions of `filter` and `add`: instants, dates and times without a zone, dates, and texts.
 *
 * @author Luc Girardin
 */
class TimesInExpressionsTest {
    private val hours = listOf(4, 5, null, 6, 7)

    /** The same times at hours of 1 January 2027, the third null: in UTC, without a zone, as texts, in a column of no class; and days. */
    private val t = columnStoreOf(
        "id" to dataColumnOf(Int::class, hours.indices.toList()),
        "at" to dataColumnOf(Instant::class, hours.map { h -> h?.let { Instant.parse("2027-01-01T0$it:00:00Z") } }),
        "wall" to dataColumnOf(LocalDateTime::class, hours.map { h -> h?.let { LocalDateTime(2027, 1, 1, it, 0) } }),
        "text" to dataColumnOf(String::class, hours.map { h -> h?.let { if (it == 7) "no time" else "2027-01-01 0$it:00:00" } }),
        "open" to dataColumnOf(Any::class, listOf(Instant.parse("2027-01-01T04:00:00Z"), LocalDateTime(2027, 1, 1, 5, 0), null, "a text", 7)),
        "day" to dataColumnOf(LocalDate::class, listOf(LocalDate(2026, 12, 31), LocalDate(2027, 1, 1), null, LocalDate(2027, 1, 2), LocalDate(2027, 1, 3))),
    )

    private fun ids(expression: String): List<Int> = t.filter(expression).rows().toList()

    @Test
    fun timesWithALiteral() {
        for (time in listOf("at", "wall")) for (literal in listOf("'2027-01-01 05:00'", "'2027-01-01T05:00:00'", "'2027-01-01T05:00:00Z'", "'2027-01-01 06:00+01:00'", "TO_DATETIME('2027-01-01 05:00')")) {
            assertEquals(listOf(3, 4), ids("$time > $literal AND $time IS NOT NULL"), "$time > $literal")
            assertEquals(listOf(0), ids("$time < $literal AND $time IS NOT NULL"), "$time < $literal")
            assertEquals(listOf(1), ids("$time = $literal"))
            assertEquals(listOf(0, 3, 4), ids("$time != $literal AND $time IS NOT NULL"))
            assertEquals(listOf(3, 4), ids("$literal < $time AND $time IS NOT NULL"))
            assertEquals(listOf(1, 3), ids("$time BETWEEN $literal AND '2027-01-01 06:00'"))
            assertEquals(listOf(1, 4), ids("$time IN ($literal, '2027-01-01 07:00')"))
            assertEquals(listOf(0, 3), ids("$time NOT IN ($literal, '2027-01-01 07:00')"))
        }
        assertEquals(listOf(1), ids("day = '2027-01-01'"))
        assertEquals(listOf(3, 4), ids("day >= '2027-01-01 12:00' AND day IS NOT NULL"))
        assertEquals(listOf(0, 1, 3, 4), ids("at >= TO_DATE('2027-01-01') AND at IS NOT NULL"))
    }

    @Test
    fun columnsOfTwoClasses() {
        // two nulls are equal, as of one class
        assertEquals(listOf(0, 1, 2, 3, 4), ids("at = wall"))
        assertEquals(emptyList(), ids("at != wall"))
        // not with a text that is no time, whatever the comparison
        assertEquals(listOf(0, 1, 2, 3), ids("at = text"))
        assertEquals(emptyList(), ids("at != text"))
        assertEquals(listOf(0, 1, 3), ids("at IN (text, '2030-01-01')"))
        assertEquals(listOf(4), ids("at IN (text, wall) AND text = 'no time'"))
        // of a column of no class the times with times, the texts with texts
        assertEquals(listOf(0, 1), ids("open = at AND at IS NOT NULL"))
        assertEquals(listOf(3), ids("open = 'a text'"))
        assertEquals(listOf(1, 3, 4), ids("open IN (wall, 'a text', 7) AND id > 0"))
        // texts as texts
        assertEquals(listOf(1, 3, 4), ids("text >= '2027-01-01 05'"))
    }

    @Test
    fun functions() {
        assertEquals(listOf(3, 4), ids("COALESCE(at, wall, day) > '2027-01-01 05:00'"))
        assertEquals(listOf(3, 4), ids("(IF id > 2 THEN at ELSE day) > '2027-01-01 05:00'"))
        assertEquals(listOf(0, 1), t.filter("COALESCE(at, 'none') != 'none'").rows().toList().take(2))
        assertEquals(listOf<Any?>("-", "five", "-", "-", "-"), t.add("x", "CASE at WHEN '2027-01-01 05:00' THEN 'five' ELSE '-' END").values("x"))
        val greatest = t.add("x", "GREATEST(wall, day)")
        assertEquals(LocalDateTime::class, greatest.getColumnClass("x"))
        assertEquals(listOf<Any?>(LocalDateTime(2027, 1, 1, 4, 0), LocalDateTime(2027, 1, 1, 5, 0), null, LocalDateTime(2027, 1, 2, 0, 0), LocalDateTime(2027, 1, 3, 0, 0)), greatest.values("x"))
        assertEquals(LocalDate(2027, 1, 1), t.add("x", "LEAST(day, '2027-01-01')").values("x")[4])
        assertEquals(Instant.parse("2027-01-01T07:00:00Z"), t.add("x", "GREATEST(text, at)").values("x")[4])
        assertEquals(listOf<Any?>(LocalDate(2026, 12, 31), null, null, LocalDate(2027, 1, 2), LocalDate(2027, 1, 3)), t.add("x", "NULLIF(day, '2027-01-01')").values("x"))
        assertEquals(listOf<Any?>(LocalDate(2026, 12, 31), LocalDate(2027, 1, 1)), t.add("x", "NULLIF(day, text)").values("x").take(2))
    }

    /** A condition gives the rows that it gives in SQL, but for the nulls, which MOLAP's comparisons have below every value. */
    @Test
    fun asInSql() {
        val sql = SqlContext().register("t", t)
        val operands = listOf("at", "wall", "day", "text", "COALESCE(at, day)", "'2027-01-01 05:00'", "'2027-01-02'", "TO_DATE('2027-01-01')", "DATE_TRUNC('day', at)")
        for (a in operands) for (b in operands) for (o in listOf("=", "<>", "<", ">", "<=", ">=")) {
            val condition = "$a $o $b"
            val result = sql.execute("SELECT id FROM t WHERE ($condition) AND id <> 2 ORDER BY id")
            assertEquals(result.rows().map { result.getValueAt(it, "id") }.toList(), ids("($condition) AND id != 2"), condition)
        }
    }

    @Test
    fun textsThatAreNoTimes() {
        for ((expression, text) in listOf("day > 'yesterday'" to "yesterday", "'x' = 'x' AND at = 'x'" to "x", "day IN ('2027-01-01', '2027-02-30')" to "2027-02-30", "at BETWEEN '2027-01-01' AND 'now'" to "now", "GREATEST(day, 'zzz') = day" to "zzz", "NULLIF(day, '')" to "")) {
            for (use in listOf<(String) -> Any?>({ t.filter(it) }, { t.add("x", it) }, { t.evaluate(it) }, { ExpressionParser.parse(it, DataFrameSchema(t)) })) {
                val e = assertFailsWith<ParseException>(expression) { use(expression) }
                assertTrue("'$text' is not a date or time" in e.message!!, e.message)
                assertEquals(expression.lastIndexOf("'$text'"), e.position, expression)
            }
        }
        // where there may be other texts
        for (expression in listOf("text = 'yesterday'", "open = 'yesterday'", "COALESCE(at, 'none') = 'none'", "text IN (at, 'yesterday')")) t.filter(expression).rowCount
    }

    @Test
    fun aCalculatedColumnKeepsTheError() {
        @Suppress("UNCHECKED_CAST")
        val frame = WrappedDataFrame(t as DataFrame<Int, String, Any?>)
        frame.addOriginalColumns()
        val late = ExpressionCalculatedColumn<Int, String, Any?>("late", "day > '2027-01-01'")
        val wrong = ExpressionCalculatedColumn<Int, String, Any?>("wrong", "IF day > 'yesterday' THEN 1 ELSE 0")
        frame.addDerivedColumn(late)
        frame.addDerivedColumn(wrong)
        assertEquals(listOf<Any?>(false, true, true), listOf(1, 3, 4).map { frame.getValueAt(it, "late") })
        assertNull(late.parseError)
        // the row without a day needs no comparison
        assertEquals(listOf<Any?>(null, null, 0, null, null), t.rows().map { frame.getValueAt(it, "wrong") }.toList())
        assertTrue("'yesterday' is not a date or time" in assertNotNull(wrong.parseError).message!!)
        wrong.expressionString = "IF day > '2027-01-01' THEN 1 ELSE 0"
        assertNull(wrong.parseError)
    }

    @Test
    fun aViewOfATableThatGrows() {
        val log = AppendableDataFrame(listOf("at" to Instant::class, "n" to Int::class))
        @Suppress("UNCHECKED_CAST")
        val result = (log as DataFrame<Any?, String, Any?>).filter("at >= '2027-01-01 05:00'")
        fun values() = result.rows().map { result.getValueAt(it, "n") }.toList()
        assertEquals(emptyList(), values())
        log.append(listOf(listOf(Instant.parse("2027-01-01T04:00:00Z"), 1), listOf(Instant.parse("2027-01-01T05:00:00Z"), 2)))
        assertEquals(listOf<Any?>(2), values())
        log.append(listOf(listOf(Instant.parse("2027-01-01T06:00:00Z"), 3)))
        assertEquals(listOf<Any?>(2, 3), values())
    }

    /** Also where one is of a column of no one type, or beside a number. */
    @Test
    fun greatestOfAnyColumns() {
        val late = Instant.parse("2027-01-05T04:00:00Z")
        val mixed = columnStoreOf(
            "open" to dataColumnOf(Any::class, listOf(late, LocalDate(2030, 1, 1), "a text")), "at" to dataColumnOf(Instant::class, List(3) { late }),
            "day" to dataColumnOf(LocalDate::class, List(3) { LocalDate(2026, 12, 31) }), "n" to dataColumnOf(Int::class, listOf(1, 2, 3)),
        )
        assertEquals(listOf<Any?>(late, LocalDate(2030, 1, 1), "a text"), mixed.add("x", "GREATEST(open, day)").values("x"))
        assertEquals(listOf<Any?>(late, late, late), mixed.add("x", "GREATEST(at, day, n)").values("x"))
        assertEquals(LocalDate(2027, 1, 4), mixed.add("x", "LEAST(open, TO_DATE('2027-01-04'))").values("x")[0])
    }

    /** Years of more than four digits, and instants further than a date and time goes. */
    @Test
    fun farYears() {
        val days = listOf(LocalDate(12345, 1, 1), LocalDate(-44, 3, 15), LocalDate(2027, 1, 1))
        val far = columnStoreOf("day" to dataColumnOf(LocalDate::class, days), "text" to dataColumnOf(String::class, days.map { it.toString() }))
        assertEquals(listOf(0, 1, 2), far.filter("day = text").rows().toList())
        assertEquals(listOf(0), far.filter("day = '+12345-01-01'").rows().toList())
        assertEquals(listOf(1), far.filter("day <= '-0044-03-15T00:00Z'").rows().toList())
        assertEquals(listOf(0, 1, 3, 4), ids("at < '+1000000000-01-01T00:00:00Z' AND at IS NOT NULL"))
    }

    @Test
    fun functionsOfSeveralClasses() {
        assertEquals(listOf(0, 1, 3, 4), ids("DATE_TRUNC('year', COALESCE(at, day)) = '2027-01-01'"))
        assertEquals(listOf(3, 4), ids("NULLIF(COALESCE(at, day), TO_DATE('2020-01-01')) > '2027-01-01 05:00'"))
    }

    /** The type of a column with texts compared with itself, or computed through many others, is known at once. */
    @Test
    fun calculatedColumnsOfOthers() {
        @Suppress("UNCHECKED_CAST")
        val frame = WrappedDataFrame(t as DataFrame<Int, String, Any?>)
        frame.addOriginalColumns()
        fun type(name: String, expression: String) = frame.also { it.addDerivedColumn(ExpressionCalculatedColumn(name, expression)) }.getColumnClass(name)
        assertEquals(Int::class, type("a", "IF a = 'x' OR a = 'y' THEN 1 ELSE IF a IN ('u', 'v') THEN 2 ELSE 3"))
        assertEquals(Int::class, type("b", "CASE b WHEN 'x' THEN 1 WHEN 'y' THEN 2 END"))
        type("g0", "id")
        for (k in 1..30) type("g$k", "GREATEST(g${k - 1}, 0)")
        assertEquals(4, (frame.getValueAt(4, "g30") as Number).toInt())
    }

    /** The error goes, and the values come, with the class of the column compared. */
    @Test
    fun aColumnThatIsNoDateAnyMore() {
        @Suppress("UNCHECKED_CAST")
        val frame = WrappedDataFrame(t as DataFrame<Int, String, Any?>)
        frame.addOriginalColumns()
        val source = ExpressionCalculatedColumn<Int, String, Any?>("a", "TO_DATE(at)")
        val column = ExpressionCalculatedColumn<Int, String, Any?>("b", "IF a = 'x' THEN 1 ELSE 0")
        val greatest = ExpressionCalculatedColumn<Int, String, Any?>("c", "GREATEST(a, '2020-01-01')")
        frame.addDerivedColumn(source, column, greatest)
        assertNull(frame.getValueAt(0, "b"))
        assertNotNull(column.parseError)
        assertEquals(LocalDate(2027, 1, 1), frame.getValueAt(0, "c"))
        source.expressionString = "IF id = 0 THEN 'x' ELSE 'y'"
        frame.modifyColumn("a", source)
        assertEquals(listOf<Any?>(1, 0, 0), (0..2).map { frame.getValueAt(it, "b") })
        assertNull(column.parseError)
        assertEquals("x", frame.getValueAt(0, "c"))
    }

    private fun DataFrame<Int, String, Any?>.values(column: String): List<Any?> = rows().map { getValueAt(it, column) }.toList()
}
