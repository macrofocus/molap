/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class)

package org.molap.sql

import org.molap.dataframe.AppendableDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.dataFrameOf
import org.molap.dataframe.toColumnStore
import org.molap.graph.ExperimentalGraphApi
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** WITH RECURSIVE. The same queries against DuckDB: SqlDuckDbOracleTest. */
class SqlRecursiveTest {
    private val staff = dataFrameOf("id", "boss", "name", "pay")(1, null, "Ada", 200, 2, 1, "Bo", 100, 3, 1, "Cy", 90, 4, 2, "Di", 50, 5, 4, "Ed", 40)
    private val roads = dataFrameOf("a", "b")("x", "y", "y", "z", "z", "x", "z", "w")
    private val ctx = SqlContext().register("staff", staff).register("roads", roads)

    private fun rows(df: DataFrame<Int, String, Any?>): List<List<Any?>> = df.rows().map { r -> df.columns().map { c -> df.getValueAt(r, c).let { if (it is Number && it.toDouble() == it.toLong().toDouble()) it.toLong() else it } } }

    private fun check(query: String, vararg expected: List<Any?>) = assertEquals(expected.toList(), rows(ctx.execute(query)), query)

    @Test
    fun series() {
        check("WITH RECURSIVE n(k) AS (SELECT 1 UNION ALL SELECT k + 1 FROM n WHERE k < 5) SELECT SUM(k) AS s, COUNT(*) AS c FROM n", listOf(15L, 5L))
        // one with no first rows, and one whose next query finds none
        check("WITH RECURSIVE n AS (SELECT id FROM staff WHERE id > 9 UNION ALL SELECT id + 1 FROM n) SELECT * FROM n")
        check("WITH RECURSIVE n AS (SELECT 1 AS k UNION ALL SELECT k + 1 FROM n WHERE FALSE) SELECT * FROM n", listOf(1L))
        val many = SqlContext().execute("WITH RECURSIVE n AS (SELECT 1 AS k UNION ALL SELECT k + 1 FROM n WHERE k < 5000) SELECT COUNT(*) AS c, MAX(k) AS m FROM n")
        assertEquals(listOf(listOf<Any?>(5000L, 5000L)), rows(many))
        // two values that go on together
        check("WITH RECURSIVE f(i, a, b) AS (SELECT 1, 0, 1 UNION ALL SELECT i + 1, b, a + b FROM f WHERE i < 10) SELECT a FROM f WHERE i = 10", listOf(34L))
    }

    @Test
    fun hierarchy() {
        check(
            """WITH RECURSIVE t AS (
                SELECT id, name, 0 AS level, name AS path FROM staff WHERE boss IS NULL
                UNION ALL SELECT s.id, s.name, t.level + 1, t.path || '/' || s.name FROM staff s JOIN t ON s.boss = t.id)
               SELECT name, level, path FROM t ORDER BY path""",
            listOf("Ada", 0L, "Ada"), listOf("Bo", 1L, "Ada/Bo"), listOf("Di", 2L, "Ada/Bo/Di"), listOf("Ed", 3L, "Ada/Bo/Di/Ed"), listOf("Cy", 1L, "Ada/Cy"),
        )
        // the totals of everything below, as the table function gives them
        val own = """WITH RECURSIVE d(ancestor, descendant) AS (SELECT id, id FROM staff UNION ALL SELECT d.ancestor, s.id FROM d JOIN staff s ON s.boss = d.descendant)
            SELECT ancestor, SUM(pay) AS pay FROM d JOIN staff s ON s.id = d.descendant GROUP BY ancestor ORDER BY ancestor"""
        val byFunction = "SELECT ancestor, SUM(pay) AS pay FROM descendants(staff, id, boss, include_self => TRUE) d JOIN staff s ON s.id = d.descendant GROUP BY ancestor ORDER BY ancestor"
        assertEquals(rows(ctx.execute(byFunction)), rows(ctx.execute(own)))
    }

    /** UNION leaves out the rows that are there already, also those with nulls, and so ends where links go round. */
    @Test
    fun circles() {
        check("WITH RECURSIVE r(n) AS (SELECT 'x' UNION SELECT roads.b FROM roads JOIN r ON roads.a = r.n) SELECT n FROM r ORDER BY n", listOf("w"), listOf("x"), listOf("y"), listOf("z"))
        check("WITH RECURSIVE r(n, e) AS (SELECT 'x', NULL UNION SELECT roads.b, NULL FROM roads JOIN r ON roads.a = r.n) SELECT n FROM r ORDER BY n", listOf("w"), listOf("x"), listOf("y"), listOf("z"))
        // among the first rows and among those of one step too; whole numbers of any class are the same
        check("WITH RECURSIVE r(k) AS (SELECT 1 UNION ALL SELECT 1 UNION SELECT (k * 1.0 + 1) FROM r WHERE k < 3) SELECT COUNT(*) AS c FROM r", listOf(3L))
        val e = assertFailsWith<SqlException> { ctx.execute("WITH RECURSIVE r(n) AS (SELECT 'x' UNION ALL SELECT roads.b FROM roads JOIN r ON roads.a = r.n) SELECT COUNT(*) AS c FROM r") }
        assertTrue("still has new rows after 100000 steps" in e.message!! && "UNION instead of UNION ALL" in e.message!!, e.message)
        assertEquals(15, e.position)
    }

    /** Where a recursive query may stand and what it may read. */
    @Test
    fun forms() {
        // one that does not read itself, others beside it, and one that reads an earlier one
        check("""WITH RECURSIVE top AS (SELECT id FROM staff WHERE boss IS NULL), t AS (SELECT id FROM top UNION ALL SELECT s.id FROM staff s, t WHERE s.boss = t.id), n AS (SELECT COUNT(*) AS c FROM t)
            SELECT c FROM n""", listOf(5L))
        // twice in the next query, in a subquery, and in one with a WITH of its own
        check("WITH RECURSIVE p(k) AS (SELECT 1 UNION ALL SELECT p.k + q.k FROM p JOIN p q ON p.k = q.k WHERE p.k < 20) SELECT k FROM p", listOf(1L), listOf(2L), listOf(4L), listOf(8L), listOf(16L), listOf(32L))
        check("WITH RECURSIVE p(k) AS (SELECT 1 UNION ALL SELECT s.m FROM (WITH h AS (SELECT k * 3 AS m FROM p) SELECT m FROM h) s WHERE s.m < 30) SELECT k FROM p", listOf(1L), listOf(3L), listOf(9L), listOf(27L))
        // an aggregate of the rows that came last
        check("WITH RECURSIVE p(k, step) AS (SELECT id, 0 FROM staff UNION ALL SELECT s, m + 1 FROM (SELECT SUM(k) AS s, MAX(step) AS m FROM p) WHERE m < 1) SELECT k FROM p WHERE step = 1", listOf(15L))
        // a name of its own hides the table, and in a subquery
        check("WITH RECURSIVE staff(k) AS (SELECT 1 UNION ALL SELECT k + 1 FROM staff WHERE k < 3) SELECT COUNT(*) AS c FROM staff", listOf(3L))
        check("SELECT COUNT(*) AS c FROM (WITH RECURSIVE n AS (SELECT 1 AS k UNION ALL SELECT k + 1 FROM n WHERE k < 4) SELECT * FROM n) s", listOf(4L))
        check("WITH recursive AS (SELECT 1 AS k) SELECT k FROM recursive", listOf(1L))
        // without RECURSIVE, the name is that of the table
        check("WITH staff AS (SELECT id FROM staff WHERE id < 3 UNION ALL SELECT id FROM staff WHERE id = 5) SELECT COUNT(*) AS c FROM staff", listOf(3L))
        // several queries that read it, in parentheses, and a table function of its rows
        check("WITH RECURSIVE p(k) AS (SELECT 1 UNION (SELECT k * 2 FROM p WHERE k < 5 UNION ALL SELECT k * 3 FROM p WHERE k < 5)) SELECT COUNT(*) AS c FROM p", listOf(8L))
        // in more parentheses, and with a WITH before its first query
        check("WITH RECURSIVE n(k) AS ((SELECT 1 UNION ALL SELECT k + 1 FROM n WHERE k < 3)) SELECT * FROM n", listOf(1L), listOf(2L), listOf(3L))
        check("WITH RECURSIVE n(k) AS (((SELECT 1) UNION ALL (SELECT k + 1 FROM n WHERE k < 3))) SELECT * FROM n", listOf(1L), listOf(2L), listOf(3L))
        check("WITH RECURSIVE n(k) AS (WITH b AS (SELECT 2 AS x) SELECT 1 UNION ALL SELECT k + x FROM n, b WHERE k < 6) SELECT * FROM n", listOf(1L), listOf(3L), listOf(5L), listOf(7L))
        check("WITH RECURSIVE p(a, b) AS (SELECT 1, 2 UNION SELECT node, node + 1 FROM components(p, a, b) WHERE node < 5) SELECT a FROM p", listOf(1L), listOf(2L), listOf(3L), listOf(4L))
    }

    @Test
    fun faults() {
        fun fails(query: String, fragment: String, at: String) {
            val e = assertFailsWith<SqlException>(query) { ctx.execute(query) }
            assertTrue(fragment in e.message!!, "\"${e.message}\" should say \"$fragment\"")
            assertEquals(query.indexOf(at), e.position, "position in $query: ${e.message}")
        }
        fails("WITH RECURSIVE n AS (SELECT * FROM n) SELECT * FROM n", "needs a query for its first rows", "n AS")
        fails("WITH RECURSIVE n AS (SELECT 1 AS k EXCEPT SELECT k FROM n) SELECT * FROM n", "needs a query for its first rows", "n AS")
        fails("WITH RECURSIVE n AS (SELECT k FROM n UNION ALL SELECT 1) SELECT * FROM n", "only after its last UNION", "n AS")
        fails("WITH RECURSIVE n AS (SELECT 1 AS k UNION ALL SELECT k + 1 FROM n LIMIT 5) SELECT * FROM n", "LIMIT and OFFSET are not supported", "n AS")
        fails("WITH RECURSIVE n AS (SELECT 1 AS k UNION ALL SELECT k, k FROM n) SELECT * FROM n", "must have 1 columns, not 2", "n AS")
        fails("WITH RECURSIVE n(a, b) AS (SELECT 1 AS k UNION ALL SELECT k FROM n) SELECT * FROM n", "2 names for 1 columns", "n(a")
        fails("WITH RECURSIVE n AS (SELECT 1 AS k UNION ALL SELECT k FROM nothing, n) SELECT * FROM n", "Unknown table 'nothing'", "nothing")
        fails("WITH RECURSIVE n AS ((SELECT 1 AS k UNION ALL SELECT k + 1 FROM n) ORDER BY k) SELECT * FROM n", "ORDER BY, LIMIT and OFFSET are not supported", "n AS")
        fails("WITH RECURSIVE n AS (WITH b AS (SELECT * FROM n) SELECT 1 AS k UNION ALL SELECT k + 1 FROM b) SELECT * FROM n", "only after its last UNION", "n AS")
        // also when there are no first rows
        fails("WITH RECURSIVE n AS (SELECT id FROM staff WHERE id > 9 UNION ALL SELECT nosuch FROM n) SELECT * FROM n", "Unknown column 'nosuch'", "nosuch")
        fails("WITH RECURSIVE n AS (SELECT id FROM staff WHERE id > 9 UNION ALL SELECT id FROM nothing, n) SELECT * FROM n", "Unknown table 'nothing'", "nothing")
        fails("WITH RECURSIVE n AS (SELECT id FROM staff WHERE id > 9 UNION ALL SELECT id, id FROM n) SELECT * FROM n", "must have 1 columns, not 2", "n AS")
        check("WITH RECURSIVE n AS (SELECT id FROM staff WHERE id > 9 UNION ALL SELECT id FROM distances(n, id, id, 77)) SELECT * FROM n")
        // too many rows, told before they are made
        fails("WITH RECURSIVE n(k) AS (SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT x.k FROM n x CROSS JOIN n y) SELECT * FROM n", "too many", "CROSS")
        fails("WITH n AS (SELECT 1 AS k UNION ALL SELECT k + 1 FROM n) SELECT * FROM n", "Unknown table 'n'", "n) SELECT")
    }

    /** What fills the memory before the steps are many: texts that get longer. */
    @Test
    fun limits() {
        val text = "x".repeat(200)
        val e = assertFailsWith<SqlException> { ctx.execute("WITH RECURSIVE r(n, path) AS (SELECT 'x', 'x' UNION ALL SELECT roads.b, r.path || '$text' FROM roads JOIN r ON roads.a = r.n) SELECT COUNT(*) AS c FROM r") }
        assertTrue(" MB, and is stopped" in e.message!!, e.message)
    }

    /** The texts of a table are counted once, not in each step; and one that is only checked is not run to its end. */
    @Test
    fun withinLimits() {
        val n = 3000
        val big = columnStoreOf("id" to dataColumnOf(Int::class, List(n) { it + 1 }), "boss" to dataColumnOf(Int::class, List(n) { it }), "name" to dataColumnOf(String::class, List(n) { "x".repeat(200) + it / 2 }))
        assertEquals(listOf(listOf<Any?>(n.toLong())), rows(big.sql("WITH RECURSIVE t(id, name) AS (SELECT id, name FROM self WHERE id = 1 UNION ALL SELECT s.id, s.name FROM self s JOIN t ON s.boss = t.id) SELECT COUNT(*) AS c FROM t")))
        check("WITH RECURSIVE n(k) AS (SELECT id FROM staff WHERE id > 9 UNION ALL SELECT x.k FROM n, (WITH RECURSIVE m(k) AS (SELECT COUNT(*) FROM n UNION ALL SELECT k - 1 FROM m WHERE k <> 1) SELECT k FROM m) x) SELECT * FROM n")
        val e = assertFailsWith<SqlException> { big.sql("WITH RECURSIVE n(k) AS (SELECT 1 FROM self WHERE id <= 700 UNION ALL SELECT x.k FROM n x JOIN n y ON x.k = y.k JOIN self ON self.id = x.k + 0 AND x.k = 1 JOIN n z ON z.k = x.k) SELECT COUNT(*) AS c FROM n") }
        assertTrue("A join of more than 200000000 rows" in e.message!!, e.message)
    }

    /** The columns are of one class, whatever numbers the first rows and the steps give: equal ones are one group. */
    @Test
    fun classes() {
        val table = columnStoreOf("a" to dataColumnOf(0L, 1L, 2L, 0L), "b" to dataColumnOf(1L, 2L, 0L, 2L), "km" to dataColumnOf(1.5, 2.0, 0.5, 1.0))
        assertEquals(
            listOf(listOf<Any?>(0L, 3L), listOf<Any?>(1L, 2L), listOf<Any?>(2L, 3L)),
            rows(table.sql("WITH RECURSIVE r(n, s) AS (SELECT 0, 0 UNION ALL SELECT self.b, s + 1 FROM self, r WHERE self.a = r.n AND s < 3) SELECT n, COUNT(*) AS c FROM r GROUP BY n ORDER BY n")),
        )
        assertEquals(
            listOf(listOf<Any?>(8L)),
            rows(table.sql("WITH RECURSIVE r(n, km) AS (SELECT 0, 0 UNION ALL SELECT self.b, r.km + self.km FROM self JOIN r ON self.a = r.n WHERE r.km < 3) SELECT SUM(km) * 0 + 8 AS km FROM r")),
        )
        val united = table.sql("SELECT 0 AS n, NULL AS t, 1 AS m UNION ALL SELECT a, 'x', km FROM self")
        assertEquals(listOf(Long::class, String::class, Double::class), united.columns().map { united.getColumnClass(it) })
        assertEquals(listOf<Any?>(0L, 1L, 2L), rows(table.sql("SELECT n, COUNT(*) AS c FROM (SELECT 0 AS n UNION ALL SELECT a FROM self) s GROUP BY n ORDER BY n")).map { it[0] })
        assertEquals(listOf<Any?>(3L, 1L, 1L), rows(table.sql("SELECT n, COUNT(*) AS c FROM (SELECT 0 AS n UNION ALL SELECT a FROM self) s GROUP BY n ORDER BY n")).map { it[1] })
        check("SELECT 1 AS k UNION SELECT 1.0", listOf(1L))
        // one that is no number is the same as itself, so that this ends
        check("WITH RECURSIVE r(k) AS (SELECT SQRT(-1) UNION SELECT k + 1 FROM r) SELECT COUNT(*) AS c FROM r", listOf(1L))
    }

    /** Numbers of two classes are equal by value: in EXCEPT and INTERSECT, as keys of joins, also those of a CASE with a NULL. */
    @Test
    fun equalNumbers() {
        check("SELECT id, name FROM staff UNION SELECT COUNT(*), 'all' FROM staff EXCEPT SELECT id, name FROM staff", listOf(5L, "all"))
        check("SELECT id, name FROM staff WHERE id < 3 UNION SELECT COUNT(*), 'all' FROM staff INTERSECT SELECT id, name FROM staff", listOf(1L, "Ada"), listOf(2L, "Bo"))
        check("SELECT id FROM staff UNION ALL SELECT 2.5 EXCEPT SELECT id FROM staff", listOf(2.5))
        check("SELECT id FROM staff EXCEPT SELECT 1.0 EXCEPT SELECT 2.0", listOf(3L), listOf(4L), listOf(5L))
        check("WITH a(id, name) AS (SELECT id, name FROM staff WHERE id < 3 UNION ALL SELECT COUNT(*) + 1, 'new' FROM staff) SELECT a.id, a.name FROM a JOIN staff t ON a.id = t.id AND a.name = t.name", listOf(1L, "Ada"), listOf(2L, "Bo"))
        check("WITH a(id) AS (SELECT id FROM staff WHERE id < 3 UNION ALL SELECT 2.5) SELECT a.id, t.name FROM a JOIN staff t ON a.id = t.id", listOf(1L, "Ada"), listOf(2L, "Bo"))
        check("SELECT id FROM staff WHERE id < 4 UNION SELECT CASE WHEN boss IS NULL THEN NULL ELSE boss END FROM staff WHERE id < 4 UNION SELECT COUNT(*) FROM staff WHERE id < 4", listOf(1L), listOf(2L), listOf(3L), listOf(null))
        val numbers = SqlContext().register("i", columnStoreOf("k" to dataColumnOf(1, 2))).register("d", columnStoreOf("a" to dataColumnOf(2.0, 2.5)))
        assertEquals(listOf(listOf<Any?>(2.5)), rows(numbers.execute("SELECT d.a FROM i RIGHT JOIN d ON i.k = d.a WHERE d.a > 2.2")))
        assertEquals(listOf(listOf<Any?>(5.5)), rows(numbers.execute("SELECT SUM(k) AS s FROM i FULL JOIN (SELECT a AS k FROM d) d USING (k)")))
        assertEquals(listOf(listOf<Any?>(2L, 2L)), rows(numbers.execute("SELECT i.k, d.a FROM i JOIN d ON i.k = d.a")))
        assertEquals(Int::class, numbers.execute("SELECT i.k, d.a FROM i JOIN d ON i.k = d.a").getColumnClass("k"))
    }

    /** The class of a column does not depend on the rows there are when the query is run. */
    @Test
    fun classesAfterChanges() {
        val h = AppendableDataFrame<String>(listOf("id" to Int::class, "parent" to Int::class, "n" to Int::class, "price" to Double::class))
        h.append(listOf(listOf(1, null, 10, 0.5)))
        val open = AppendableDataFrame<String>(listOf("x" to Any::class))
        val c = "WITH RECURSIVE c(id, v) AS (SELECT id, n FROM h WHERE parent IS NULL UNION ALL SELECT h.id, h.price FROM h JOIN c ON h.parent = c.id)"
        val context = SqlContext().register("h", h).register("o", open).register("b", columnStoreOf("big" to dataColumnOf(3L)))
        val queries = listOf("$c SELECT SUM(v + 1) AS s FROM c", "$c SELECT v FROM c UNION ALL SELECT big FROM b", "$c SELECT id, v AS a, COALESCE(v, 0) AS u FROM c", "SELECT big FROM b UNION ALL SELECT x FROM o")
        val frames = queries.map { context.execute(it).also { f -> f.toColumnStore() } }
        h.append(listOf(listOf(2, 1, 20, 1.5)))
        open.append(listOf(listOf(2.5)))
        for ((k, frame) in frames.withIndex()) assertEquals(rows(context.execute(queries[k])), rows(frame.toColumnStore()), queries[k])
        assertEquals(listOf(listOf<Any?>(13.5)), rows(frames[0].toColumnStore()))
        assertEquals(listOf(listOf<Any?>(3L), listOf<Any?>(2.5)), rows(frames[3]))
    }

    /** Two tables whose names differ only by case, also when they are no longer registered. */
    @Test
    fun names() {
        val table = MutableColumnStoreDataFrame(columnStoreOf("id" to dataColumnOf(1, 2, 3, 4), "boss" to dataColumnOf(0, 1, 2, 9)))
        val context = SqlContext().register("Staff", table).register("staff", columnStoreOf("id" to dataColumnOf(1, 2, 3, 4), "boss" to dataColumnOf(0, 1, 2, 1)))
        val found = context.execute("WITH RECURSIVE t(id, lvl) AS (SELECT id, 0 FROM Staff WHERE boss = 0 UNION ALL SELECT s.id, t.lvl + 1 FROM staff s JOIN t ON s.boss = t.id) SELECT id, lvl FROM t")
        val expected = listOf(listOf<Any?>(1L, 0L), listOf<Any?>(2L, 1L), listOf<Any?>(4L, 1L), listOf<Any?>(3L, 2L))
        assertEquals(expected, rows(found))
        context.unregister("staff")
        context.unregister("Staff")
        table.setValueAt(3, "boss", 8)
        assertEquals(expected, rows(found))
    }

    /** The rows follow the tables, also both of an EXCEPT and an INTERSECT. */
    @Test
    fun followsItsTables() {
        val table = MutableColumnStoreDataFrame(columnStoreOf("id" to dataColumnOf(1, 2, 3, 4), "boss" to dataColumnOf(0, 1, 2, 9)))
        val found = table.sql("WITH RECURSIVE t(id) AS (SELECT 1 UNION ALL SELECT s.id FROM self s JOIN t ON s.boss = t.id) SELECT id FROM t")
        assertEquals(listOf(listOf<Any?>(1L), listOf<Any?>(2L), listOf<Any?>(3L)), rows(found))
        table.setValueAt(3, "boss", 1)
        assertEquals(listOf(listOf<Any?>(1L), listOf<Any?>(2L), listOf<Any?>(4L), listOf<Any?>(3L)), rows(found))
        val below = "WITH RECURSIVE t(id) AS (SELECT 1 UNION ALL SELECT s.id FROM self s JOIN t ON s.boss = t.id) SELECT id FROM self"
        val others = table.sql("$below EXCEPT SELECT id FROM t")
        val same = table.sql("$below INTERSECT SELECT id FROM t")
        assertEquals(0 to 4, others.rowCount to same.rowCount)
        table.setValueAt(3, "boss", 9)
        assertEquals(1 to 3, others.rowCount to same.rowCount)
    }

    /** What is reachable in random networks, against a search by hand. */
    @Test
    fun reachable() {
        val random = Random(4)
        repeat(30) {
            val n = random.nextInt(2, 25)
            val links = List(random.nextInt(0, 60)) { random.nextInt(n) to random.nextInt(n) }
            val table = columnStoreOf("a" to dataColumnOf(Int::class, links.map { it.first }), "b" to dataColumnOf(Int::class, links.map { it.second }))
            val steps = LinkedHashMap<Int, Int>().apply { put(0, 0) }
            val open = ArrayDeque(listOf(0))
            while (open.isNotEmpty()) { val at = open.removeFirst(); for ((a, b) in links) if (a == at && b !in steps) { steps[b] = steps.getValue(a) + 1; open.add(b) } }
            val found = rows(table.sql("WITH RECURSIVE r(node) AS (SELECT 0 UNION SELECT self.b FROM r JOIN self ON self.a = r.node) SELECT node FROM r"))
            assertEquals(steps.keys.map { listOf<Any?>(it.toLong()) }.sortedBy { it[0] as Long }, found.sortedBy { it[0] as Long })
        }
    }
}
