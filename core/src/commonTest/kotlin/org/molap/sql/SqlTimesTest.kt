/*
 * Copyright (c) 2027 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.sql

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import org.molap.dataframe.AppendableDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Times of different classes compared in SQL: instants, dates and times without a zone, dates, and texts.
 *
 * @author Luc Girardin
 */
class SqlTimesTest {
    private val hours = listOf(4, 5, null, 6, 7)

    /** The same times at hours of 1 January 2027, the third null: in UTC, without a zone, as texts, in a column of no class; and days. */
    private val t = columnStoreOf(
        "id" to dataColumnOf(Int::class, hours.indices.toList()),
        "at" to dataColumnOf(Instant::class, hours.map { h -> h?.let { Instant.parse("2027-01-01T0$it:00:00Z") } }),
        "wall" to dataColumnOf(LocalDateTime::class, hours.map { h -> h?.let { LocalDateTime(2027, 1, 1, it, 0) } }),
        "text" to dataColumnOf(String::class, hours.map { h -> h?.let { if (it == 7) "no time" else "2027-01-01 0$it:00:00" } }),
        "open" to dataColumnOf(Any::class, listOf(Instant.parse("2027-01-01T04:00:00Z"), LocalDateTime(2027, 1, 1, 5, 0), null, "a text", 7)),
        "day" to dataColumnOf(LocalDate::class, listOf(LocalDate(2026, 12, 31), LocalDate(2027, 1, 1), null, LocalDate(2027, 1, 2), LocalDate(2027, 1, 3))),
        "daytext" to dataColumnOf(String::class, listOf("2026-12-31", "2027-01-01", null, "2027-01-02", "2027-01-03")),
    )
    private val context = SqlContext().register("t", t)

    private fun column(query: String): List<Any?> = context.execute(query).let { df -> df.rows().map { df.getValueAt(it, df.getColumnKey(0)) } }

    private fun ids(condition: String): List<Any?> = column("SELECT id FROM t WHERE $condition ORDER BY id")

    /** The error of a query, whose place is where [at] is. */
    private fun fails(query: String, fragment: String, at: String) {
        val e = assertFailsWith<SqlException>(query) { context.execute(query) }
        assertTrue(fragment in e.message!!, "$query: ${e.message}")
        assertEquals(query.indexOf(at), e.position, query)
    }

    @Test
    fun timesWithALiteral() {
        for (time in listOf("at", "wall")) for (literal in listOf("TIMESTAMP '2027-01-01 05:00:00'", "TIMESTAMP '2027-01-01T05:00:00'", "'2027-01-01 05:00:00'", "'2027-01-01T05:00:00'", "'2027-01-01T05:00:00Z'", "'2027-01-01 06:00:00+01:00'", "'2027-01-01 05:00Z'", "'2027-01-01 06:00+01:00'", "TIMESTAMP '2027-01-01T06:00:00+01:00'")) {
            assertEquals(listOf<Any?>(3, 4), ids("$time > $literal"), "$time > $literal")
            assertEquals(listOf<Any?>(1, 3, 4), ids("$time >= $literal"))
            assertEquals(listOf<Any?>(0), ids("$time < $literal"))
            assertEquals(listOf<Any?>(0, 1), ids("$time <= $literal"))
            assertEquals(listOf<Any?>(1), ids("$time = $literal"))
            assertEquals(listOf<Any?>(0, 3, 4), ids("$time <> $literal"))
            assertEquals(listOf<Any?>(0, 3, 4), ids("$time != $literal"))
            // the literal on the left
            assertEquals(listOf<Any?>(3, 4), ids("$literal < $time"))
            assertEquals(listOf<Any?>(0, 1), ids("NOT ($time > $literal)"))
            assertEquals(listOf<Any?>(1, 3), ids("$time BETWEEN $literal AND '2027-01-01 06:00'"))
            assertEquals(listOf<Any?>(0, 4), ids("$time NOT BETWEEN $literal AND TIMESTAMP '2027-01-01 06:00:00'"))
            assertEquals(listOf<Any?>(1, 4), ids("$time IN ($literal, '2027-01-01 07:00:00')"))
            assertEquals(listOf<Any?>(0, 3), ids("$time NOT IN ($literal, TIMESTAMP '2027-01-01 07:00:00')"))
            assertEquals(listOf<Any?>(2), ids("($time > $literal) IS NULL"))
            assertEquals(listOf<Any?>(0, 3, 4), ids("$time > $literal OR $time < $literal"))
        }
    }

    @Test
    fun timesWithADate() {
        for (time in listOf("at", "wall")) {
            assertEquals(listOf<Any?>(0, 1, 3, 4), ids("$time >= DATE '2027-01-01'"))
            assertEquals(listOf<Any?>(0, 1, 3, 4), ids("$time > '2027-01-01' AND $time < '2027-01-02'"))
            assertEquals(emptyList(), ids("$time = DATE '2027-01-01'"))
            assertEquals(listOf<Any?>(3, 4), ids("$time < day"))
        }
    }

    @Test
    fun datesWithTextsAndTimes() {
        for (literal in listOf("'2027-01-01'", "DATE '2027-01-01'", "TIMESTAMP '2027-01-01 00:00:00'", "'2027-01-01 00:00:00'")) {
            assertEquals(listOf<Any?>(1), ids("day = $literal"), literal)
            assertEquals(listOf<Any?>(3, 4), ids("day > $literal"), literal)
            assertEquals(listOf<Any?>(0, 3, 4), ids("day <> $literal"), literal)
        }
        // a time of the day is not left out
        assertEquals(listOf<Any?>(3, 4), ids("day >= '2027-01-01 12:00:00'"))
        assertEquals(emptyList(), ids("day = '2027-01-01 12:00:00'"))
        assertEquals(listOf<Any?>(0, 1), ids("day IN ('2026-12-31', '2027-01-01')"))
        assertEquals(listOf<Any?>(0, 1, 3, 4), ids("day = daytext"))
    }

    @Test
    fun columnsOfTwoClasses() {
        assertEquals(listOf<Any?>(0, 1, 3, 4), ids("at = wall"))
        assertEquals(emptyList(), ids("at <> wall"))
        // a text that is no time is null, as of a CAST
        assertEquals(listOf<Any?>(0, 1, 3), ids("at = text"))
        assertEquals(listOf<Any?>(2, 4), ids("(wall = text) IS NULL"))
        assertEquals(listOf<Any?>(1, 3), ids("text > TIMESTAMP '2027-01-01 04:30:00'"))
        // of a column of no class the times
        assertEquals(listOf<Any?>(1), ids("open = TIMESTAMP '2027-01-01 05:00:00'"))
        assertEquals(listOf<Any?>(0, 1), ids("open = at"))
        // texts stay texts
        assertEquals(listOf<Any?>(1, 3, 4), ids("text >= '2027-01-01 05'"))
    }

    @Test
    fun expressionsOfTimes() {
        assertEquals(listOf<Any?>(3, 4), ids("DATE_TRUNC('hour', at) > TIMESTAMP '2027-01-01 05:00:00'"))
        assertEquals(listOf<Any?>(3, 4), ids("COALESCE(at, TIMESTAMP '2000-01-01 00:00:00') > TIMESTAMP '2027-01-01 05:00:00'"))
        assertEquals(listOf<Any?>(3, 4), ids("CAST(at AS TIMESTAMP) > TIMESTAMP '2027-01-01 05:00:00'"))
        assertEquals(listOf<Any?>(0, 1, 3, 4), ids("TO_DATE(at) = '2027-01-01'"))
        assertEquals(listOf<Any?>(3, 4), ids("CASE WHEN id > 1 THEN at END > '2027-01-01 05:00:00'"))
        assertEquals(listOf<Any?>(3, 4), ids("((at)) > ('2027-01-01 05:00:00')"))
        assertEquals(listOf<Any?>(3, 4), ids("t.at > '2027-01-01 05:00:00'"))
    }

    @Test
    fun values() {
        assertEquals(listOf<Any?>(false, false, null, true, true), column("SELECT CASE WHEN at IS NULL THEN NULL ELSE at > TIMESTAMP '2027-01-01 05:00:00' END AS b FROM t ORDER BY id"))
        assertEquals(listOf<Any?>(0, 0, 0, 1, 1), column("SELECT CASE WHEN at > '2027-01-01 05:00:00' THEN 1 ELSE 0 END AS b FROM t ORDER BY id"))
        assertEquals(
            listOf<Any?>("four", "five", "-", "-", "-"),
            column("SELECT CASE at WHEN '2027-01-01 04:00:00' THEN 'four' WHEN TIMESTAMP '2027-01-01 05:00:00' THEN 'five' ELSE '-' END AS b FROM t ORDER BY id"),
        )
        assertEquals(listOf<Any?>(false, false, true, true), column("SELECT at > '2027-01-01 05:00:00' AS b FROM t WHERE at IS NOT NULL ORDER BY id"))
        assertEquals(listOf<Any?>(2L), column("SELECT SUM(CASE WHEN at > '2027-01-01 05:00:00' THEN 1 ELSE 0 END) AS n FROM t").map { (it as Number).toLong() })
    }

    @Test
    fun groups() {
        assertEquals(listOf<Any?>(1), column("SELECT id % 2 AS odd FROM t GROUP BY id % 2 HAVING MIN(at) >= TIMESTAMP '2027-01-01 05:00:00'"))
        assertEquals(listOf<Any?>(0), column("SELECT id % 2 AS odd, MAX(at) AS last FROM t GROUP BY id % 2 HAVING last > '2027-01-01 06:30:00'"))
        assertEquals(listOf<Any?>(1, 1), column("SELECT COUNT(*) AS n, DATE_TRUNC('hour', at) AS h FROM t GROUP BY DATE_TRUNC('hour', at) HAVING DATE_TRUNC('hour', at) > '2027-01-01 05:00:00'").map { (it as Number).toInt() })
        assertEquals(listOf<Any?>(1, 1), column("SELECT COUNT(*) AS n, DATE_TRUNC('hour', at) AS h FROM t GROUP BY h HAVING h > '2027-01-01 05:00:00'").map { (it as Number).toInt() })
        // grouped by a condition, which is found again
        assertEquals(listOf<Any?>(true), column("SELECT at > '2027-01-01 05:00:00' AS late FROM t GROUP BY at > '2027-01-01 05:00:00' HAVING at > '2027-01-01 05:00:00'"))
        assertEquals(listOf<Any?>(3, 4, 0, 1, 2), column("SELECT id FROM t ORDER BY CASE WHEN at > '2027-01-01 05:00:00' THEN 0 ELSE 1 END, id"))
        assertEquals(listOf<Any?>(3, 4), column("SELECT id FROM (SELECT id, MAX(at) AS last FROM t GROUP BY id) q WHERE last > '2027-01-01 05:00:00' ORDER BY id"))
    }

    @Test
    fun joins() {
        val events = columnStoreOf(
            "name" to dataColumnOf(String::class, listOf("a", "b", "c", "d")),
            "wall" to dataColumnOf(LocalDateTime::class, listOf(LocalDateTime(2027, 1, 1, 5, 0), LocalDateTime(2027, 1, 1, 7, 0), LocalDateTime(2027, 1, 1, 9, 0), null)),
            "at" to dataColumnOf(LocalDateTime::class, listOf(LocalDateTime(2027, 1, 1, 5, 0), LocalDateTime(2027, 1, 1, 7, 0), LocalDateTime(2027, 1, 1, 9, 0), null)),
            "text" to dataColumnOf(String::class, listOf("2027-01-01 05:00", "2027-01-01T07:00:00Z", "no time", null)),
        )
        context.register("e", events)
        fun pairs(from: String): Set<Pair<Any?, Any?>> = context.execute("SELECT t.id, e.name FROM $from").let { df -> df.rows().map { df.getValueAt(it, "id") to df.getValueAt(it, "name") }.toSet() }
        val matched = setOf<Pair<Any?, Any?>>(1 to "a", 4 to "b")
        assertEquals(matched, pairs("t JOIN e ON t.at = e.wall"))
        assertEquals(matched, pairs("t JOIN e ON e.wall = t.at"))
        assertEquals(matched, pairs("t JOIN e ON t.at = e.text"))
        assertEquals(matched, pairs("t JOIN e USING (at)"))
        assertEquals(matched, pairs("t, e WHERE t.at = e.wall"))
        assertEquals(matched + setOf(0 to null, 2 to null, 3 to null), pairs("t LEFT JOIN e ON t.at = e.wall"))
        assertEquals(matched + setOf(null to "c", null to "d"), pairs("t RIGHT JOIN e ON t.at = e.wall"))
        assertEquals(matched + setOf(0 to null, 2 to null, 3 to null, null to "c", null to "d"), pairs("t FULL JOIN e ON t.at = e.wall"))
        assertEquals(setOf<Pair<Any?, Any?>>(3 to "a", 4 to "a"), pairs("t JOIN e ON t.at > e.wall"))
        // the columns keep their own values
        val joined = context.execute("SELECT t.at AS a, e.wall AS w, e.text AS x FROM t JOIN e ON t.at = e.wall ORDER BY t.id")
        assertEquals(listOf<Any?>(Instant.parse("2027-01-01T05:00:00Z"), LocalDateTime(2027, 1, 1, 5, 0), "2027-01-01 05:00"), listOf("a", "w", "x").map { joined.getValueAt(joined.getRowKey(0), it) })
        val using = context.execute("SELECT at, name FROM t JOIN e USING (at) ORDER BY name")
        assertEquals(Instant.parse("2027-01-01T05:00:00Z"), using.getValueAt(using.getRowKey(0), "at"))
    }

    @Test
    fun textsThatAreNoTimes() {
        fails("SELECT id FROM t WHERE at > 'yesterday'", "'yesterday' is not a date or time", "'yesterday'")
        fails("SELECT id FROM t WHERE day IN ('2027-01-01', '2027-02-30')", "'2027-02-30' is not a date or time", "'2027-02-30'")
        fails("SELECT id FROM t WHERE at > TIMESTAMP '2027-13-01 00:00:00'", "'2027-13-01 00:00:00' is not a date or time", "TIMESTAMP '")
        fails("SELECT DATE '01/02/2027' AS d", "'01/02/2027' is not a date or time", "DATE '")
    }

    @Test
    fun aViewOfATableThatGrows() {
        val log = AppendableDataFrame(listOf("at" to Instant::class, "n" to Int::class))
        @Suppress("UNCHECKED_CAST")
        val result = SqlContext().register("log", log as DataFrame<*, String, *>).execute("SELECT n FROM log WHERE at >= TIMESTAMP '2027-01-01 05:00:00'")
        fun values() = result.rows().map { result.getValueAt(it, "n") }
        assertEquals(emptyList(), values())
        log.append(listOf(listOf(Instant.parse("2027-01-01T04:00:00Z"), 1), listOf(Instant.parse("2027-01-01T05:00:00Z"), 2)))
        assertEquals(listOf<Any?>(2), values())
        log.append(listOf(listOf(Instant.parse("2027-01-01T06:00:00Z"), 3)))
        assertEquals(listOf<Any?>(2, 3), values())
    }

    /** Columns named as words of SQL, after their table. */
    @Test
    fun columnsNamedAsWords() {
        val shifts = columnStoreOf(
            "id" to dataColumnOf(Int::class, listOf(0, 1, 2)),
            "start" to dataColumnOf(Instant::class, listOf(3, 4, 6).map { Instant.parse("2027-01-01T0$it:00:00Z") }),
            "end" to dataColumnOf(Instant::class, listOf(4, 5, 5).map { Instant.parse("2027-01-01T0$it:00:00Z") }),
            "when" to dataColumnOf(Int::class, listOf(1, 2, 3)),
        )
        context.register("s", shifts)
        fun shifts(condition: String) = column("SELECT s.id FROM s WHERE $condition ORDER BY s.id")
        assertEquals(listOf<Any?>(0, 1), shifts("(s.end > s.start)"))
        assertEquals(listOf<Any?>(2), shifts("NOT (s.end > s.start)"))
        assertEquals(listOf<Any?>(1), shifts("(s.when = 2 AND HOUR(s.end) > 4)"))
        assertEquals(listOf<Any?>(1), shifts("s.start >= '2027-01-01 04:00:00' AND s.end <= '2027-01-01 05:00:00' AND s.when < 3"))
        assertEquals(listOf<Any?>(0), shifts("TIMESTAMP '2027-01-01 04:30:00' >= s.end"))
        assertEquals(listOf<Any?>(1), column("SELECT t.id FROM t JOIN s ON t.wall >= s.start AND t.wall < s.end WHERE s.id = 1 AND t.id < 2").map { (it as Int) + 1 })
    }

    /** Groups by conditions on times, and names of the SELECT that hide those of columns. */
    @Test
    fun groupsByConditions() {
        for (condition in listOf("day > TIMESTAMP '2027-01-01 00:00:00' AND id > 3", "day > TIMESTAMP '2027-01-01 00:00:00' OR id > 3", "day IN ('2027-01-01 00:00:00', wall)")) {
            val n = column("SELECT COUNT(*) AS n FROM t WHERE $condition").map { (it as Number).toInt() }
            assertEquals(n, column("SELECT COUNT(*) AS n, day, $condition AS c FROM t GROUP BY day, $condition HAVING $condition").map { (it as Number).toInt() }.let { listOf(it.sum()) }, condition)
        }
        assertEquals(listOf<Any?>(1), column("SELECT id % 2 AS odd, MAX(at) AS text FROM t GROUP BY id % 2 HAVING SUM(CASE WHEN text = 'no time' THEN 1 ELSE 0 END) = 0"))
    }

    @Test
    fun expressionsOfTimesOfSeveralClasses() {
        for (literal in listOf("'2027-01-01 05:00:00'", "TIMESTAMP '2027-01-01 05:00:00'")) {
            assertEquals(listOf<Any?>(3, 4), ids("COALESCE(at, wall, day) > $literal"))
            assertEquals(listOf<Any?>(3, 4), ids("CASE WHEN id > 2 THEN at ELSE day END > $literal"))
            assertEquals(listOf<Any?>(3, 4), ids("GREATEST(wall, day) > $literal"))
            assertEquals(listOf<Any?>(1), ids("LEAST(at, '2027-01-01 05:30:00') = $literal"))
        }
        // not if it can be another text
        assertEquals(listOf<Any?>(2), ids("COALESCE(at, 'none') = 'none'"))
    }

    /** The texts of an IN or CASE are those of a column of no one type. */
    @Test
    fun textsOfAColumnOfNoType() {
        assertEquals(listOf<Any?>(1, 3, 4), ids("open IN (TIMESTAMP '2027-01-01 05:00:00', 'a text', 7)"))
        assertEquals(listOf<Any?>("-", "time", "-", "text", "-"), column("SELECT CASE open WHEN TIMESTAMP '2027-01-01 05:00:00' THEN 'time' WHEN 'a text' THEN 'text' ELSE '-' END AS b FROM t ORDER BY id"))
    }

    /** Two columns of no one type, in a condition and as the key of a join. */
    @Test
    fun columnsOfNoType() {
        val at = Instant.parse("2027-01-02T00:00:00Z")
        context.register("o", columnStoreOf("id" to dataColumnOf(Int::class, listOf(0, 1, 2, 3)), "a" to dataColumnOf(Any::class, listOf(at, LocalDate(2027, 1, 2), "a text", 1)), "b" to dataColumnOf(Any::class, listOf(LocalDateTime(2027, 1, 2, 0, 0), at, "a text", 1.0))))
        assertEquals(listOf<Any?>(0, 1, 2, 3), column("SELECT id FROM o WHERE a = b ORDER BY id"))
        for (from in listOf("o x JOIN o y ON x.a = y.b", "o x, o y WHERE x.a = y.b")) assertEquals(listOf<Any?>(0, 0, 1, 1, 2, 3), column("SELECT x.id FROM $from ORDER BY 1"), from)
    }

    @Test
    fun nullIf() {
        assertEquals(listOf<Any?>(null, null, null, null, null), column("SELECT NULLIF(at, wall) AS n FROM t"))
        assertEquals(listOf<Any?>(LocalDate(2026, 12, 31), null, null, LocalDate(2027, 1, 2), LocalDate(2027, 1, 3)), column("SELECT NULLIF(day, '2027-01-01') AS n FROM t ORDER BY id"))
        fails("SELECT NULLIF(at, 'yesterday') AS n FROM t", "'yesterday' is not a date or time", "'yesterday'")
    }

    /** The column of a USING is that of its side, with its class and the texts that are no times. */
    @Test
    fun columnsOfUsing() {
        val e = columnStoreOf(
            "name" to dataColumnOf(String::class, listOf("a", "b", "c")),
            "at" to dataColumnOf(String::class, listOf("2027-01-01 05:00", "no time", null)),
            "day" to dataColumnOf(LocalDateTime::class, listOf(LocalDateTime(2027, 1, 1, 0, 0), LocalDateTime(2027, 1, 1, 9, 0), null)),
        )
        context.register("e", e)
        assertEquals(listOf<Any?>("2027-01-01 05:00", "no time", null), column("SELECT at, name FROM e LEFT JOIN t USING (at) ORDER BY name"))
        assertEquals(listOf<Any?>("2027-01-01 05:00", "no time", null), column("SELECT at, name FROM t RIGHT JOIN e USING (at) ORDER BY name"))
        assertEquals(listOf<Any?>(LocalDate(2026, 12, 31), LocalDate(2027, 1, 1), null, LocalDate(2027, 1, 2), LocalDate(2027, 1, 3)), column("SELECT day FROM t LEFT JOIN e USING (day) ORDER BY t.id"))
        assertTrue("no time" in column("SELECT at FROM t FULL JOIN e USING (at)"))
        assertEquals(setOf<Any?>(LocalDateTime::class, null), column("SELECT day FROM t FULL JOIN e USING (day)").map { it?.let { v -> v::class } }.toSet())
    }
}
