/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.sql

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.molap.TestTools
import org.molap.dataframe.DataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.dataFrameOf
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Instant

/**
 * The queries of [SqlContext] against DuckDB as an oracle (its command-line tool, `duckdb`;
 * skipped without it): the same queries on the same data, written to CSV for DuckDB, their results equal
 * (numbers to 1e-9, relatively), in order where the query orders its rows fully, as sets of rows otherwise.
 */
class SqlDuckDbOracleTest {
    private val categories = listOf("alpha", "beta", "gamma", "delta", "epsilon")
    private val regionNames = listOf("north", "south", "east", "west")

    private val t: DataFrame<Int, String, Any?>
    private val regions = dataFrameOf("region", "manager", "target")(
        "north", "ann", 100.0,
        "south", "bob", 200.0,
        "east", "cid", 150.0,
        "central", "dan", 50.0,
    )

    /** A hierarchy with some at the top, and links that go round. */
    private val staff: DataFrame<Int, String, Any?>
    private val links: DataFrame<Int, String, Any?>

    /** Instants, dates and times without a zone, dates, and texts of them, some at the same time. */
    private val times: DataFrame<Int, String, Any?>

    init {
        val random = Random(20261207)
        @Suppress("UNCHECKED_CAST")
        staff = dataFrameOf("id", "boss", "pay")(*(1..400).flatMap { listOf<Any?>(it, if (it < 4) null else random.nextInt(1, it), random.nextInt(30, 200)) }.toTypedArray()) as DataFrame<Int, String, Any?>
        @Suppress("UNCHECKED_CAST")
        links = dataFrameOf("a", "b", "km")(*(1..150).flatMap { listOf<Any?>(random.nextInt(60), random.nextInt(60), random.nextInt(1, 1000) / 10.0) }.toTypedArray()) as DataFrame<Int, String, Any?>
        val values = ArrayList<Any?>()
        for (id in 1..3000) {
            values.add(id)
            values.add(if (random.nextDouble() < 0.05) null else categories[random.nextInt(categories.size)])
            values.add(regionNames[random.nextInt(regionNames.size)])
            values.add(if (random.nextDouble() < 0.05) null else (random.nextInt(-20000, 100000)) / 100.0)
            values.add(if (random.nextDouble() < 0.05) null else random.nextInt(0, 51))
            values.add(if (random.nextDouble() < 0.05) null else random.nextBoolean())
        }
        @Suppress("UNCHECKED_CAST")
        t = dataFrameOf("id", "category", "region", "value", "units", "active")(*values.toTypedArray()) as DataFrame<Int, String, Any?>
        // every 6 hours of 4 days
        fun time() = if (random.nextDouble() < 0.05) null else LocalDateTime(2027, 1, random.nextInt(1, 5), random.nextInt(4) * 6, 0)
        val ids = (1..500).toList()
        times = columnStoreOf(
            "id" to dataColumnOf(Int::class, ids),
            "moment" to dataColumnOf(Instant::class, ids.map { time()?.toInstant(TimeZone.UTC) }),
            "wall" to dataColumnOf(LocalDateTime::class, ids.map { time() }),
            "day" to dataColumnOf(LocalDate::class, ids.map { time()?.date }),
            "text" to dataColumnOf(String::class, ids.map { time()?.toString() }),
        )
    }

    private val queries = listOf(
        true to "SELECT id FROM times WHERE moment > TIMESTAMP '2027-01-02 12:00:00' ORDER BY id",
        true to "SELECT id FROM times WHERE NOT (moment <= '2027-01-02 12:00:00') ORDER BY id",
        true to "SELECT id FROM times WHERE moment <> TIMESTAMP '2027-01-02 12:00:00' OR wall = '2027-01-02' ORDER BY id",
        true to "SELECT id FROM times WHERE moment BETWEEN DATE '2027-01-02' AND '2027-01-03 06:00:00' ORDER BY id",
        true to "SELECT id FROM times WHERE wall NOT BETWEEN DATE '2027-01-02' AND TIMESTAMP '2027-01-03 06:00:00' ORDER BY id",
        true to "SELECT id FROM times WHERE moment IN ('2027-01-01 00:00:00', '2027-01-02 12:00:00', NULL) ORDER BY id",
        true to "SELECT id FROM times WHERE wall NOT IN (day, TIMESTAMP '2027-01-02 12:00:00') ORDER BY id",
        true to "SELECT id, moment = wall, moment < wall, wall >= day, (moment > day) IS NULL FROM times WHERE moment IS NOT NULL AND wall IS NOT NULL AND day IS NOT NULL ORDER BY id",
        true to "SELECT id FROM times WHERE day >= '2027-01-02' AND day < TIMESTAMP '2027-01-03 06:00:00' ORDER BY id",
        true to "SELECT id FROM times WHERE CAST(text AS TIMESTAMP) = wall OR moment > wall ORDER BY id",
        true to "SELECT id, CASE wall WHEN day THEN 'midnight' WHEN moment THEN 'same' ELSE 'other' END AS c FROM times ORDER BY id",
        false to "SELECT day, COUNT(*) FROM times GROUP BY day HAVING MAX(moment) > TIMESTAMP '2027-01-03 20:00:00' AND MIN(wall) < '2027-01-02 12:00:00'",
        false to "SELECT a.id, b.id FROM times a JOIN times b ON a.moment = b.wall WHERE a.id < 60",
        false to "SELECT a.id, b.id FROM times a LEFT JOIN times b ON a.wall = b.day AND a.id = b.id",
        false to "SELECT a.id, b.id FROM times a FULL JOIN times b ON a.moment = b.day WHERE a.id < 60 OR b.id < 60",
        false to "SELECT COUNT(*) FROM times a JOIN times b ON a.moment > b.wall AND a.id < 40 AND b.id < 40",
        true to "SELECT * FROM t WHERE value > 50 AND units < 10 ORDER BY id",
        true to "SELECT id, value * units AS revenue FROM t WHERE category = 'beta' OR units IS NULL ORDER BY id",
        true to "SELECT category, COUNT(*), COUNT(value), SUM(units), AVG(value), MIN(value), MAX(value) FROM t GROUP BY category ORDER BY category",
        false to "SELECT region, category, SUM(value * units) AS revenue, COUNT(DISTINCT units) FROM t GROUP BY region, category",
        false to "SELECT region, MEDIAN(value), STDDEV(value), VAR_POP(value), STDDEV_POP(value), VARIANCE(value) FROM t GROUP BY region",
        false to "SELECT region, QUANTILE_CONT(value, 0.9), PERCENTILE_CONT(0.25) WITHIN GROUP (ORDER BY units), PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY value DESC) FROM t GROUP BY region",
        true to "SELECT COUNT(*), SUM(value), AVG(units), MIN(category), MAX(category), COUNT(DISTINCT category) FROM t",
        true to "SELECT COUNT(*), SUM(value), MAX(region) FROM t WHERE value > 1e9",
        true to "SELECT category, SUM(units) AS u FROM t GROUP BY category HAVING SUM(units) > 100 AND COUNT(*) > 10 ORDER BY u DESC, category",
        true to "SELECT t.id, r.manager, r.target FROM t JOIN regions r ON t.region = r.region WHERE t.id < 200 ORDER BY t.id",
        true to "SELECT t.id, r.manager, r.region FROM t LEFT JOIN regions r ON t.region = r.region WHERE t.id < 100 ORDER BY t.id",
        false to "SELECT r.region, COUNT(t.id), MIN(t.region) FROM t RIGHT JOIN regions r ON t.region = r.region GROUP BY r.region",
        false to "SELECT COALESCE(t.region, r.region) AS reg, COUNT(*), COUNT(t.id), SUM(r.target) FROM t FULL JOIN regions r ON r.region = t.region GROUP BY 1",
        false to "SELECT r.manager, SUM(t.value * t.units) / COUNT(*) FROM t JOIN regions r USING (region) GROUP BY r.manager",
        false to "SELECT region, COUNT(*) FROM t FULL JOIN regions USING (region) GROUP BY region",
        false to "SELECT DISTINCT region, category FROM t",
        true to "SELECT id FROM t ORDER BY value DESC NULLS FIRST, id LIMIT 20 OFFSET 5",
        true to "SELECT id, units FROM t ORDER BY units, id DESC LIMIT 30",
        true to "SELECT id, category FROM t WHERE category IN ('alpha', 'gamma') AND value BETWEEN 10 AND 20 ORDER BY id",
        true to "SELECT id FROM t WHERE category LIKE '%ta' AND NOT (units > 25 OR value < 0) ORDER BY id",
        true to "SELECT id FROM t WHERE NOT active OR NOT (value > 0) OR category IS NULL ORDER BY id",
        true to "SELECT id FROM t WHERE NOT active ORDER BY id",
        true to "SELECT id FROM t WHERE NOT (active AND units > 10) ORDER BY id",
        true to "SELECT id FROM t WHERE NOT (NOT active OR units > 10) ORDER BY id",
        false to "SELECT region, SUM(CASE WHEN NOT active THEN 1 ELSE 0 END) AS n FROM t GROUP BY region",
        true to "SELECT a.id FROM t a JOIN t b ON a.id = b.id AND NOT b.active ORDER BY a.id",
        true to "SELECT id, CAST(CAST(units AS VARCHAR) AS DOUBLE) + 0.5 AS u, CAST(CAST(value AS VARCHAR) AS DOUBLE) AS v FROM t ORDER BY id",
        true to "SELECT id FROM t WHERE NOT (CAST(CAST(units AS VARCHAR) AS DOUBLE) > 9) ORDER BY id",
        false to "SELECT region, SUM(CAST(CAST(units AS VARCHAR) AS DOUBLE)) AS s, SUM(CAST(active AS DOUBLE)) AS a FROM t GROUP BY region",
        false to "SELECT CAST('1.5' AS DOUBLE) AS a, CAST(' -2e3 ' AS DOUBLE) AS b, CAST(TRUE AS DOUBLE) AS c, CAST(NULL AS DOUBLE) AS d FROM t WHERE id = 1",
        true to "SELECT id FROM t WHERE units NOT IN (value, 3) ORDER BY id",
        true to "SELECT id FROM t WHERE units IN (value * 2, id, 7) ORDER BY id",
        true to "SELECT id FROM t WHERE NOT (20 BETWEEN units AND value) ORDER BY id",
        true to "SELECT id FROM t WHERE (active = (units > 25)) IS NULL ORDER BY id",
        true to "SELECT id FROM t WHERE (active OR units > 25) IS NOT NULL ORDER BY id",
        true to "SELECT id FROM t WHERE (units > 25) = active ORDER BY id",
        true to "SELECT id FROM t WHERE NOT COALESCE(active, units > 25) OR NOT units ORDER BY id",
        true to "SELECT id, CASE units WHEN value THEN 1 WHEN id THEN 2 ELSE 3 END AS c FROM t ORDER BY id",
        true to "SELECT id, GREATEST(units, value) AS g, LEAST(units, value, 10) AS l, GREATEST(category, region) AS r FROM t ORDER BY id",
        true to "SELECT id, COALESCE(CASE WHEN value < 0 THEN NULL ELSE value END, 0) AS v, CASE WHEN units > 9 THEN NULL ELSE units END + 1 AS u FROM t ORDER BY id",
        true to "SELECT a.id FROM t a JOIN t b ON CASE WHEN a.units > 0 THEN a.units ELSE NULL END = b.id WHERE b.id < 40 ORDER BY a.id",
        false to "SELECT units > 25 AS many, COUNT(*) FROM t GROUP BY units > 25 HAVING NOT (units > 25)",
        true to "SELECT id, CASE WHEN value > 500 THEN 'high' WHEN value > 0 THEN 'low' ELSE 'neg' END AS band FROM t ORDER BY id LIMIT 300",
        true to "SELECT id, CASE units WHEN 0 THEN 'none' WHEN 50 THEN 'all' END FROM t WHERE id < 300 ORDER BY id",
        false to "SELECT CASE WHEN units >= 25 THEN 'many' ELSE 'few' END AS size, COUNT(*), AVG(value) FROM t GROUP BY 1",
        false to "SELECT region FROM t WHERE id < 50 UNION ALL SELECT region FROM regions",
        false to "SELECT region FROM t UNION SELECT region FROM regions",
        false to "SELECT region FROM regions EXCEPT SELECT region FROM t",
        false to "SELECT region FROM regions INTERSECT SELECT region FROM t",
        false to "WITH c AS (SELECT category, region, SUM(units) AS u FROM t GROUP BY category, region) SELECT region, MAX(u), COUNT(*) FROM c GROUP BY region",
        false to "SELECT s.category, s.n FROM (SELECT category, COUNT(*) AS n FROM t WHERE active GROUP BY category) s WHERE s.n > 5",
        false to "SELECT category || '-' || region AS k, COUNT(*) FROM t WHERE category IS NOT NULL GROUP BY category || '-' || region",
        true to "SELECT UPPER(region), LENGTH(category), ABS(value), ROUND(SQRT(ABS(value)), 3), SUBSTRING(region, 2, 3), STRPOS(region, 't') FROM t WHERE id <= 30 ORDER BY id",
        true to "SELECT t.id, u.id FROM t JOIN t AS u ON t.id + 1 = u.id WHERE t.category = u.category AND t.id < 300 ORDER BY t.id",
        true to "SELECT SUM(units) * 1.0 / COUNT(units), MAX(value) - MIN(value) FROM t",
        true to "SELECT region, category, units FROM t WHERE units > 45 ORDER BY 1, 2 DESC, 3, id",
        true to "SELECT COUNT(*) FROM t CROSS JOIN regions WHERE t.region = regions.region",
        false to "SELECT category, COUNT(*) FROM t WHERE value IS NULL OR units IS NULL GROUP BY category",
        false to "SELECT region, SUM(CASE WHEN active THEN units ELSE 0 END) AS active_units FROM t GROUP BY region",
        true to "SELECT id, CAST(units AS DOUBLE) / 4, CAST(id AS VARCHAR) FROM t WHERE id < 10 ORDER BY id",
        true to "SELECT category, COUNT(*) AS n FROM t GROUP BY category ORDER BY n DESC, category LIMIT 3",
        true to "SELECT region, SUM(units) FROM t GROUP BY region HAVING MIN(value) < -150 OR MAX(units) < 50 ORDER BY region",
        false to "SELECT a.category, b.manager FROM (SELECT DISTINCT category, region FROM t) a JOIN regions b ON a.region = b.region AND b.target > 120",
        true to "SELECT COUNT(*) FROM t WHERE units BETWEEN 10 AND 20 AND value NOT BETWEEN 0 AND 100",
        false to "SELECT units % 7 AS m, COUNT(*) FROM t WHERE units IS NOT NULL GROUP BY units % 7",
        true to "SELECT COUNT(*), COUNT(category) FROM t WHERE category <> 'beta'",
        true to "SELECT COUNT(*) FROM t WHERE category NOT IN ('alpha', 'beta') OR category NOT LIKE 'g%'",
        true to "SELECT id FROM t WHERE NOT (category = 'alpha') AND units > 40 ORDER BY id",
        false to "SELECT category, COUNT(*) FROM t WHERE region <> 'north' AND NOT active GROUP BY category",
        true to "WITH RECURSIVE n(k) AS (SELECT 1 UNION ALL SELECT k + 1 FROM n WHERE k < 200) SELECT k, k % 7 FROM n ORDER BY k",
        false to "WITH RECURSIVE s AS (SELECT id, 0 AS level, CAST(id AS VARCHAR) AS path FROM staff WHERE boss IS NULL UNION ALL " +
            "SELECT staff.id, s.level + 1, s.path || '/' || CAST(staff.id AS VARCHAR) FROM staff JOIN s ON staff.boss = s.id) SELECT * FROM s",
        false to "WITH RECURSIVE d(top, id) AS (SELECT id, id FROM staff UNION ALL SELECT d.top, s.id FROM d JOIN staff s ON s.boss = d.id) " +
            "SELECT top, COUNT(*), SUM(pay), AVG(pay), MAX(pay) FROM d JOIN staff USING (id) GROUP BY top",
        false to "WITH RECURSIVE up(id, boss) AS (SELECT id, boss FROM staff WHERE id > 390 UNION SELECT s.id, s.boss FROM staff s JOIN up ON s.id = up.boss) SELECT * FROM up",
        false to "WITH RECURSIVE r(a, b) AS (SELECT a, b FROM links WHERE a < 5 UNION SELECT r.a, l.b FROM r JOIN links l ON r.b = l.a) SELECT * FROM r",
        false to "WITH RECURSIVE r(node, steps, km) AS (SELECT 0, 0, CAST(0 AS DOUBLE) UNION ALL SELECT l.b, r.steps + 1, r.km + l.km FROM links l JOIN r ON l.a = r.node WHERE r.steps < 5) " +
            "SELECT node, MIN(steps), MIN(km), COUNT(*) FROM r GROUP BY node",
        false to "WITH RECURSIVE r(node) AS (SELECT 0 UNION (SELECT b FROM links JOIN r ON a = node WHERE km < 30 UNION ALL SELECT a FROM links JOIN r ON b = node WHERE km > 80)) SELECT node FROM r",
        false to "WITH RECURSIVE big AS (SELECT id, boss FROM staff WHERE pay > 40), s AS (SELECT id FROM big WHERE boss IS NULL UNION ALL SELECT big.id FROM big, s WHERE big.boss = s.id), " +
            "c AS (SELECT COUNT(*) AS n FROM s) SELECT n, id FROM c CROSS JOIN s",
        false to "WITH RECURSIVE r(node, a, x) AS (SELECT 0, NULL, 'x' UNION SELECT l.b, NULL, 'x' FROM links l JOIN r ON l.a = r.node) SELECT node, x FROM r WHERE a IS NULL",
        // the first rows of another class of numbers than the steps
        false to "WITH RECURSIVE r(node, s) AS (SELECT 0, 0 UNION ALL SELECT l.b, s + 1 FROM links l, r WHERE l.a = r.node AND s < 4) SELECT node, COUNT(*), COUNT(DISTINCT s) FROM r GROUP BY node",
        false to "WITH RECURSIVE r(k, s) AS (SELECT 0, 1 UNION ALL SELECT MAX(k) + 1, COUNT(*) FROM r HAVING MAX(k) < 3) SELECT s, COUNT(*) FROM r GROUP BY s",
        false to "WITH RECURSIVE r(k) AS (WITH b AS (SELECT 2 AS x) SELECT 1 UNION ALL SELECT k + x FROM r, b WHERE k < 60) SELECT k FROM r",
        false to "WITH RECURSIVE r(k) AS ((SELECT 1 UNION ALL SELECT k + 1 FROM r WHERE k < 30)) SELECT k FROM r EXCEPT SELECT id FROM staff WHERE id < 20",
        // numbers of two classes as the same
        false to "SELECT id, pay FROM staff UNION SELECT COUNT(*), 1 FROM staff EXCEPT SELECT id, pay FROM staff",
        false to "SELECT id FROM staff UNION ALL SELECT 2.5 INTERSECT SELECT id FROM staff",
        false to "SELECT id FROM staff WHERE id < 5 UNION SELECT CASE WHEN boss IS NULL THEN NULL ELSE boss END FROM staff WHERE id < 9 UNION SELECT COUNT(*) FROM staff WHERE id < 4",
        false to "SELECT s.id, c.n FROM (SELECT COUNT(*) AS n, id FROM staff GROUP BY id) c JOIN staff s ON c.n = s.id AND c.id = s.id",
        false to "SELECT s.id, b FROM staff s RIGHT JOIN (SELECT b * 1.0 AS b FROM links) l ON s.id = l.b",
        // || with nulls, and weaker than the arithmetic
        true to "SELECT id, category || '-' || units, 'x' || units + id, category || region IS NULL FROM t WHERE id < 200 ORDER BY id",
        false to "SELECT category || units AS k, COUNT(*) FROM t WHERE NOT category || region = 'alphanorth' GROUP BY category || units",
        // zeros of both signs
        true to "SELECT COUNT(*), COUNT(DISTINCT z) FROM (SELECT - ABS(CAST(units AS DOUBLE)) * 0 AS z FROM t) q WHERE z = 0 AND z >= 0 AND z IN (0, 1)",
        false to "SELECT z + 0, COUNT(*) FROM (SELECT CASE WHEN id % 2 = 0 THEN - ABS(CAST(units AS DOUBLE)) ELSE CAST(units AS DOUBLE) END AS z FROM t WHERE units < 3) q GROUP BY z",
        false to "SELECT a.id, b.id FROM t a JOIN t b ON - ABS(CAST(a.units AS DOUBLE)) = CAST(b.units AS DOUBLE)",
        true to "SELECT id FROM t WHERE units < 2 ORDER BY CASE WHEN id % 2 = 0 THEN - ABS(CAST(units AS DOUBLE)) ELSE CAST(units AS DOUBLE) END, id",
    )

    @Test
    fun sameAsDuckDb() {
        val duckdb = TestTools.require("duckdb")
        val dir = File(System.getProperty("java.io.tmpdir"), "molap-sql-oracle-${ProcessHandle.current().pid()}").apply { mkdirs() }
        try {
            val tFile = File(dir, "t.csv").apply { writeText(csv(t)) }
            val rFile = File(dir, "regions.csv").apply { writeText(csv(regions)) }
            val setup = "CREATE VIEW t AS SELECT * FROM read_csv('${tFile.path}', header = true, nullstr = '', " +
                "columns = {'id': 'INTEGER', 'category': 'VARCHAR', 'region': 'VARCHAR', 'value': 'DOUBLE', 'units': 'INTEGER', 'active': 'BOOLEAN'}); " +
                "CREATE VIEW regions AS SELECT * FROM read_csv('${rFile.path}', header = true, nullstr = '', " +
                "columns = {'region': 'VARCHAR', 'manager': 'VARCHAR', 'target': 'DOUBLE'}); " +
                view(dir, "staff", staff, "{'id': 'INTEGER', 'boss': 'INTEGER', 'pay': 'INTEGER'}") + view(dir, "links", links, "{'a': 'INTEGER', 'b': 'INTEGER', 'km': 'DOUBLE'}") +
                "SET TimeZone = 'UTC'; " + view(dir, "times", times, "{'id': 'INTEGER', 'moment': 'TIMESTAMPTZ', 'wall': 'TIMESTAMP', 'day': 'DATE', 'text': 'VARCHAR'}")
            val ctx = SqlContext().register("t", t).register("regions", regions).register("staff", staff).register("links", links).register("times", times)
            val failures = ArrayList<String>()
            for ((ordered, query) in queries) {
                val expected = run(duckdb, setup + query + ";")
                val result = try {
                    ctx.execute(query)
                } catch (e: Exception) {
                    failures.add("$query\n  failed: ${e.message}")
                    continue
                }
                val actual = (0 until result.rowCount).map { r -> result.columns().map { c -> cell(result.getValueAt(result.getRowKey(r), c)) } }
                val e = if (ordered) expected else expected.sortedWith(ROWS)
                val a = if (ordered) actual else actual.sortedWith(ROWS)
                if (e.size != a.size || e.indices.any { r -> e[r].size != a[r].size || e[r].indices.any { c -> !same(e[r][c], a[r][c]) } }) {
                    val first = e.indices.firstOrNull { r -> r >= a.size || e[r].size != a[r].size || e[r].indices.any { c -> !same(e[r][c], a[r][c]) } }
                    failures.add("$query\n  DuckDB ${e.size} rows, MOLAP ${a.size}; first difference at row $first: ${first?.let { e.getOrNull(it) }} vs ${first?.let { a.getOrNull(it) }}")
                }
            }
            println("SQL oracle: ${queries.size - failures.size} of ${queries.size} queries equal to DuckDB's")
            if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun view(dir: File, name: String, df: DataFrame<Int, String, Any?>, columns: String): String {
        val file = File(dir, "$name.csv").apply { writeText(csv(df)) }
        return "CREATE VIEW $name AS SELECT * FROM read_csv('${file.path}', header = true, nullstr = '', columns = $columns); "
    }

    private fun csv(df: DataFrame<Int, String, Any?>): String = buildString {
        append(df.columns().joinToString(",")).append('\n')
        for (r in 0 until df.rowCount) {
            append(df.columns().joinToString(",") { c -> df.getValueAt(df.getRowKey(r), c)?.toString() ?: "" }).append('\n')
        }
    }

    private fun run(duckdb: String, sql: String): List<List<String>> {
        val process = ProcessBuilder(duckdb, "-no-agent", "-csv", "-noheader", "-nullvalue", NULL, "-c", sql).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        if (process.waitFor() != 0) fail("DuckDB failed on $sql:\n$output")
        return output.lines().filter { it.isNotEmpty() }.map { parseCsvLine(it) }
    }

    private fun parseCsvLine(line: String): List<String> {
        val cells = ArrayList<String>()
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && line.getOrNull(i + 1) == '"' -> { sb.append('"'); i++ }
                c == '"' -> quoted = !quoted
                !quoted && c == ',' -> { cells.add(sb.toString()); sb.clear() }
                else -> sb.append(c)
            }
            i++
        }
        cells.add(sb.toString())
        return cells
    }

    private fun cell(value: Any?): String = when (value) {
        null -> NULL
        is Double -> if (value == kotlin.math.floor(value) && abs(value) < 1e15) value.toLong().toString() else value.toString()
        else -> value.toString()
    }

    private fun same(e: String, a: String): Boolean {
        if (e == a) return true
        val x = e.toDoubleOrNull() ?: return false
        val y = a.toDoubleOrNull() ?: return false
        return abs(x - y) <= 1e-9 * maxOf(1.0, abs(x))
    }

    private companion object {
        const val NULL = "\\N"

        /** The order of rows for comparing sets of rows: numbers rounded, so that nearly equal ones sort alike. */
        val ROWS = Comparator<List<String>> { a, b ->
            for (i in 0 until minOf(a.size, b.size)) {
                val c = key(a[i]).compareTo(key(b[i]))
                if (c != 0) return@Comparator c
            }
            a.size - b.size
        }

        fun key(s: String): String = s.toDoubleOrNull()?.let { String.format(Locale.ROOT, "%+.6e", it) } ?: s
    }
}
