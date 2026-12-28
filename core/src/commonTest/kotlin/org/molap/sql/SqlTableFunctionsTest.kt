/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class)

package org.molap.sql

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.dataFrameOf
import org.molap.graph.Direction
import org.molap.graph.ExperimentalGraphApi
import org.molap.network.NodeMeasures
import org.molap.network.hierarchy
import org.molap.network.networkOf
import org.molap.network.networkOfLinks
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The table functions of SQL give what the networks and hierarchies of Kotlin do. */
class SqlTableFunctionsTest {
    private val flights = dataFrameOf("from", "to", "km", "seats")(
        "ZRH", "JFK", 6326.0, 230,
        "JFK", "LAX", 3983.0, 180,
        "ZRH", "LHR", 788.0, 150,
        "LHR", "LAX", 8780.0, 300,
        "LAX", "HNL", 4113.0, 200,
        "SYD", "AKL", 2156.0, 170,
        "AKL", null, 100.0, 1,
        "ZRH", "LAX", 9500.0, 280,
    )
    private val airports = dataFrameOf("code", "country")("ZRH", "CH", "JFK", "US", "LAX", "US", "LHR", "GB", "HNL", "US", "SYD", "AU", "AKL", "NZ", "GVA", "CH")
    private val staff = dataFrameOf("employee", "manager", "name", "salary")(
        1, null, "Ada", 200,
        2, 1, "Bo", 100,
        3, 1, "Cy", 90,
        4, 2, "Di", 50,
        5, 4, "Ed", 40,
    )
    private val parts = dataFrameOf("whole", "part", "n")("bike", "wheel", 2.0, "wheel", "spoke", 32.0, "bike", "frame", 1.0, "frame", "bolt", 4.0, "wheel", "bolt", 1.0)
    private val ctx = SqlContext().register("flights", flights).register("airports", airports).register("staff", staff).register("parts", parts)

    private fun rows(df: DataFrame<*, String, *>): List<List<Any?>> = df.columns().map { df.valuesOf(it) }.let { columns -> List(df.rowCount) { r -> columns.map { it[r] } } }

    private fun DataFrame<*, String, *>.valuesOf(column: String): List<Any?> {
        @Suppress("UNCHECKED_CAST") val df = this as DataFrame<Any?, String, Any?>
        return df.rows().map { df.getValueAt(it, column) }
    }

    private fun same(expected: DataFrame<*, String, *>, query: String) {
        val found = ctx.execute(query)
        assertEquals(expected.columns().toList(), found.columns().toList(), query)
        assertEquals(rows(expected), rows(found), query)
    }

    @Test
    fun measuresOfNodes() {
        val links = networkOfLinks(flights, "from", "to", "node")
        val undirected = networkOfLinks(flights, "from", "to", "node", directed = false)
        val withSeats = networkOfLinks(flights, "from", "to", "node", weight = "seats")
        fun degrees(m: NodeMeasures<String>) = with(m) { degree("degree"); degree("in_degree", Direction.IN); degree("out_degree", Direction.OUT); neighbors("neighbors") }
        val cases = listOf(
            "components(flights, 'from', 'to')" to links.nodes { components("component") },
            "strong_components(flights, 'from', 'to')" to links.nodes { strongComponents("component") },
            "degrees(flights, 'from', 'to')" to links.nodes { degrees(this) },
            "degrees(flights, 'from', 'to', directed => FALSE)" to undirected.nodes { degrees(this) },
            "distances(flights, 'from', 'to', 'ZRH')" to links.nodes { distance("ZRH", "distance") },
            "distances(flights, 'from', 'to', start => 'HNL', length => 'km', directed => false)" to undirected.nodes { distance("HNL", "distance", length = "km") },
            "pagerank(flights, 'from', 'to')" to links.nodes { pageRank("rank") },
            "pagerank(flights, 'from', 'to', weight => 'seats', damping => 0.5)" to withSeats.nodes { pageRank("rank", damping = 0.5) },
            "centrality(flights, 'from', 'to', length => km)" to links.nodes { betweenness("betweenness", "km"); closeness("closeness", "km") },
            "centrality(flights, 'from', 'to', samples => 3)" to links.nodes { betweenness("betweenness", samples = 3); closeness("closeness", samples = 3) },
            "cores(flights, 'from', 'to')" to links.nodes { cores("core") },
            "clustering(flights, 'from', 'to')" to links.nodes { triangles("triangles"); clustering("clustering") },
            "communities(flights, 'from', 'to')" to links.nodes { communities("community") },
            "communities(flights, 'from', 'to', weight => 'seats', resolution => 4)" to withSeats.nodes { communities("community", resolution = 4.0) },
            "louvain(flights, 'from', 'to')" to links.nodes { louvain("community") },
            "louvain(flights, 'from', 'to', weight => 'seats')" to withSeats.nodes { louvain("community") },
            "pagerank(flights, 'from', 'to', directed => FALSE)" to undirected.nodes { pageRank("rank") },
            "centrality(flights, 'from', 'to', directed => FALSE)" to undirected.nodes { betweenness("betweenness"); closeness("closeness") },
            "topological_order(flights, 'from', 'to')" to links.nodes { topologicalOrder("position") },
            "shortest_path(flights, 'from', 'to', 'ZRH', 'HNL', length => 'km')" to links.shortestPath("ZRH", "HNL", "km"),
            "shortest_path(flights, 'from', 'to', 'HNL', 'ZRH', directed => FALSE)" to undirected.shortestPath("HNL", "ZRH"),
            "quantities(parts, 'whole', 'part', 'bike', 'n')" to networkOfLinks(parts, "whole", "part", "node").quantities("bike", "quantity", "n"),
        )
        for ((call, expected) in cases) same(expected, "SELECT * FROM $call")
        // each argument counts: no two calls of a function give the same
        for (group in cases.groupBy { it.first.substringBefore('(') }.values) for (a in group) for (b in group) if (a !== b && "weight =>" !in a.first + b.first) {
            assertTrue(rows(a.second) != rows(b.second), "${a.first} and ${b.first}")
        }
        // each is there
        assertEquals(TableFunction.ALL.keys - setOf("hierarchy", "descendants"), cases.map { it.first.substringBefore('(') }.toSet())
    }

    /** With a table of the nodes, all of them are there, with their columns. */
    @Test
    fun tableOfNodes() {
        val network = networkOf(airports, "code", flights, "from", "to")
        same(network.nodes { components("component") }, "SELECT * FROM components(flights, 'from', 'to', nodes => airports, key => 'code')")
        val made = dataFrameOf("name", "price")("bike", 900, "wheel", 90, "spoke", 1, "bolt", 1, "frame", 300, "bell", 9)
        same(networkOf(made, "name", parts, "whole", "part").quantities("wheel", "quantity", "n"), "SELECT * FROM quantities(parts, 'whole', 'part', 'wheel', 'n', nodes => (SELECT * FROM made), key => 'name')".also { ctx.register("made", made) })
        assertEquals(listOf(listOf("US", 3L)), rows(ctx.execute("""
            SELECT country, COUNT(*) AS n FROM components(flights, "from", "to", key => code, nodes => airports) c
            WHERE c.component = 0 GROUP BY country HAVING COUNT(*) > 1""")).map { listOf(it[0], (it[1] as Number).toLong()) })
    }

    @Test
    fun hierarchies() {
        val hierarchy = staff.hierarchy("employee", "manager")
        same(hierarchy.nodes { level("level"); root("root"); leaf("leaf"); descendants("descendants"); path("path") }, "SELECT * FROM hierarchy(staff, 'employee', 'manager')")
        assertEquals(listOf<Any?>("Ada", "Ada > Bo", "Ada > Cy", "Ada > Bo > Di", "Ada > Bo > Di > Ed"), ctx.execute("SELECT path FROM hierarchy(staff, 'employee', 'manager', name => 'name', separator => ' > ')").valuesOf("path"))
        assertEquals(List<Any?>(5) { "Ada" }, ctx.execute("SELECT root FROM hierarchy(staff, 'employee', 'manager', name => name)").valuesOf("root"))
        assertEquals(
            listOf(listOf<Any?>(1, 2, 1), listOf<Any?>(1, 3, 1), listOf<Any?>(2, 4, 1), listOf<Any?>(1, 4, 2), listOf<Any?>(4, 5, 1), listOf<Any?>(2, 5, 2), listOf<Any?>(1, 5, 3)),
            rows(ctx.execute("SELECT ancestor, descendant, levels FROM descendants(staff, 'employee', 'manager')")),
        )
        // the roll-up of Kotlin
        val rolled = hierarchy.rollUp { sum("salary", into = "salaries") }
        val sums = ctx.execute("SELECT ancestor, SUM(s.salary) AS salaries FROM descendants(staff, 'employee', 'manager', include_self => TRUE) d JOIN staff s ON d.descendant = s.employee GROUP BY ancestor ORDER BY ancestor")
        assertEquals(rolled.valuesOf("salaries").map { (it as Number).toDouble() }, sums.valuesOf("salaries").map { (it as Number).toDouble() })
    }

    /** The pairs of random trees against those found by going up. */
    @Test
    fun pairsOfTrees() {
        val random = Random(9)
        repeat(40) {
            val n = random.nextInt(0, 30)
            val order = List(n) { it }.shuffled(random)
            val parents = arrayOfNulls<Int>(n)
            for (k in 1 until n) if (random.nextInt(6) > 0) parents[order[k]] = order[random.nextInt(k)]
            val table = columnStoreOf("id" to dataColumnOf(*Array(n) { it }), "above" to dataColumnOf(Int::class, parents.asList()))
            for (self in listOf(false, true)) {
                val expected = (0 until n).flatMap { node ->
                    generateSequence(node) { parents[it] }.toList().withIndex().filter { self || it.index > 0 }.map { (levels, above) -> listOf<Any?>(above, node, levels) }
                }
                assertEquals(expected, rows(table.sql("SELECT * FROM descendants(self, 'id', 'above', include_self => $self)")))
            }
        }
    }

    /** The tables are queries, WITH queries and joins like others, and what is given follows them. */
    @Test
    fun withinQueries() {
        assertEquals(listOf(listOf<Any?>("ZRH", 0.0), listOf<Any?>("LHR", 788.0)), rows(ctx.execute("""
            WITH near AS (SELECT * FROM flights WHERE km < 5000)
            SELECT node, distance FROM distances(near, 'from', 'to', 'ZRH', length => 'km') WHERE distance IS NOT NULL ORDER BY distance""")))
        assertEquals(listOf(listOf<Any?>("ZRH"), listOf<Any?>("LHR")), rows(ctx.execute("SELECT d.node FROM Distances((SELECT * FROM flights WHERE km < 5000), 'FROM', 'to', 'ZRH') AS d JOIN airports a ON a.code = d.node WHERE d.distance >= 0 ORDER BY d.distance")))
        // keys that are numbers, also below 0
        val numbers = dataFrameOf("a", "b")(-1, 2, 2, 3)
        assertEquals(listOf<Any?>(0.0, 1.0, 2.0), numbers.sql("SELECT distance FROM distances(self, 'a', 'b', -1)").valuesOf("distance"))
        // no links at all
        assertEquals(0, ctx.execute("SELECT * FROM components((SELECT * FROM flights WHERE km < 0), 'from', 'to')").rowCount)
        // an alias of the same name as a function is none
        assertEquals(1L, (ctx.register("components", numbers).execute("SELECT COUNT(*) AS n FROM components WHERE a = 2").valuesOf("n")[0] as Number).toLong())
    }

    /** Paths of more characters than there may be are no matter to a query without them; the pairs have a limit. */
    @Test
    fun deepHierarchy() {
        val n = 50_000
        val chain = columnStoreOf("id" to dataColumnOf(*Array(n) { it }), "above" to dataColumnOf(Int::class, List(n) { if (it == 0) null else it - 1 }))
        assertEquals(n - 1, chain.sql("SELECT MAX(level) AS deepest FROM hierarchy(self, 'id', 'above')").valuesOf("deepest")[0])
        val e = assertFailsWith<SqlException> { chain.sql("SELECT path FROM hierarchy(self, 'id', 'above')").valuesOf("path") }
        assertEquals(17, e.position)
        assertTrue("shorter texts" in e.message!!, e.message)
        val pairs = assertFailsWith<SqlException> { chain.sql("SELECT COUNT(*) AS n FROM descendants(self, 'id', 'above')") }
        assertTrue("There are 1249975000 pairs" in pairs.message!!, pairs.message)
    }

    /** What a query gives follows its tables, its rows numbered from 0. */
    @Test
    fun followsItsTables() {
        val links = MutableColumnStoreDataFrame(columnStoreOf("a" to dataColumnOf(1, 2, 3, 4), "b" to dataColumnOf(2, 1, 4, 3), "w" to dataColumnOf(5, 1, 7, 2)))
        for (query in listOf("SELECT node, degree FROM degrees(self, a, b) WHERE degree = 2", "SELECT node, degree FROM degrees(self, a, b) ORDER BY degree DESC, node", "SELECT a FROM self WHERE w > 0")) {
            val found = links.sql(query)
            rows(found)
            val b = links.getValueAt(1, "b")
            val w = links.getValueAt(1, "w")
            links.setValueAt(1, "b", 3)
            links.setValueAt(1, "w", -6)
            assertEquals(rows(links.sql(query)), rows(found), query)
            assertEquals(List(found.rowCount) { it }, found.rows().toList(), query)
            links.setValueAt(1, "b", b)
            links.setValueAt(1, "w", w)
        }
    }

    /** What changes is told as the tables tell it, but for rows that are numbered anew. */
    @Test
    fun events() {
        val table = MutableColumnStoreDataFrame(columnStoreOf("a" to dataColumnOf(1, 2, 3), "b" to dataColumnOf(4, 5, 6)))
        val told = ArrayList<String>()
        val frames = listOf("SELECT a, b FROM self", "SELECT a, b FROM self WHERE b > 4", "SELECT * FROM self").map { table.sql(it) }
        for ((k, frame) in frames.withIndex()) frame.addDataFrameListener(object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) {
                told.add("$k ${event.affectedRows?.toList()} ${event.affectedColumns?.toList()}")
            }
        })
        table.setValueAt(1, "b", 50)
        assertEquals(listOf("0 [1] [b]", "2 [1] [b]"), told.filter { !it.startsWith("1") }.sorted())
        assertEquals(listOf(listOf<Any?>(2, 50), listOf<Any?>(3, 6)), rows(frames[1]))
        assertEquals(6, frames[1].getValueAt(1, "b"))
        assertEquals(6, frames[0].getValueAt(2, "b"))
    }

    /** Dates and what else is neither a text nor a number are given as text. */
    @Test
    fun keysOfOtherClasses() {
        val days = columnStoreOf("a" to dataColumnOf(Any::class, listOf(LocalDate(2026, 1, 1), LocalDate(2026, 1, 2))), "b" to dataColumnOf(Any::class, listOf(LocalDate(2026, 1, 2), LocalDate(2026, 1, 5))))
        assertEquals(listOf<Any?>(null, 0.0, 1.0), days.sql("SELECT distance FROM distances(self, a, b, '2026-01-02')").valuesOf("distance"))
        val times = columnStoreOf("a" to dataColumnOf(Any::class, listOf(LocalDateTime(2026, 1, 1, 10, 30))), "b" to dataColumnOf(Any::class, listOf(LocalDateTime(2026, 1, 2, 10, 30, 5))))
        for (start in listOf("2026-01-01T10:30", "2026-01-01 10:30", "2026-01-01 10:30:00", "2026-01-01T10:30:00.000")) {
            assertEquals(listOf<Any?>(0.0, 1.0), times.sql("SELECT distance FROM distances(self, a, b, '$start')").valuesOf("distance"), start)
        }
        assertFailsWith<SqlException> { times.sql("SELECT distance FROM distances(self, a, b, '2026-01-01 10:31')") }
        val decimals = columnStoreOf("a" to dataColumnOf(1.5f, 0.1f), "b" to dataColumnOf(0.1f, 3f))
        assertEquals(listOf<Any?>(1.0, 0.0, 2.0), decimals.sql("SELECT distance FROM distances(self, a, b, 1.5) ORDER BY node").valuesOf("distance"))
        assertEquals(1, decimals.sql("SELECT * FROM shortest_path(self, a, b, 0.1, 3)").rowCount)
        val ids = columnStoreOf("a" to dataColumnOf(9007199254740992L), "b" to dataColumnOf(9007199254740994L))
        assertFailsWith<SqlException> { ids.sql("SELECT * FROM distances(self, a, b, 9007199254740993)") }
        assertEquals(listOf<Any?>(9007199254740994L), ids.sql("SELECT node FROM distances(self, a, b, 9007199254740994) WHERE distance = 0").valuesOf("node"))
        assertEquals(2, days.sql("SELECT * FROM shortest_path(self, a, b, '2026-01-01', '2026-01-05')").rowCount)
    }

    @Test
    fun faults() {
        fun failsAt(query: String, fragment: String, at: String) {
            val e = assertFailsWith<SqlException>(query) { ctx.execute(query) }
            assertTrue(fragment in e.message!!, "\"${e.message}\" should say \"$fragment\"")
            assertEquals(query.indexOf(at), e.position, "position of the error in $query: ${e.message}")
        }
        failsAt("SELECT * FROM generate_series(1, 5)", "Unknown table function 'generate_series'; there are centrality, clustering", "generate_series")
        failsAt("SELECT * FROM components(flights, 'from')", "The argument to is missing: components(links, from, to, [nodes => …], [key => …])", "components")
        failsAt("SELECT * FROM components(flights, 'from', 'to', 'x')", "Too many", "'x'")
        failsAt("SELECT * FROM components(flights, 'from', 'too')", "Unknown column 'too'", "'too'")
        failsAt("SELECT * FROM components(trains, 'from', 'to')", "Unknown table 'trains'", "trains")
        failsAt("SELECT * FROM components(flights, 'from', 'to', weight => 'km')", "No parameter 'weight'", "'km'")
        failsAt("SELECT * FROM distances(flights, 'from', start => 'ZRH', 'to')", "come first", "'to'")
        failsAt("SELECT * FROM distances(flights, 'from', 'to', 'ZRH', start => 'JFK')", "twice", "'JFK'")
        failsAt("SELECT * FROM distances(flights, 'from', 'to', 'XXX')", "distances: No node 'XXX' (", "'XXX'")
        failsAt("SELECT * FROM shortest_path(staff, 'manager', 'employee', 1, '5')", "No node '5', but one with the number 5: write it without quotes", "'5'")
        failsAt("SELECT * FROM quantities((SELECT '1' AS a, '2' AS b, 3 AS n), a, b, 1, n)", "No node 1, but one with the text '1': write it in quotes", "1, n")
        failsAt("SELECT * FROM distances(flights, 'from', 'to', ZRH)", "a text in single quotes or a number, not 'ZRH'", "ZRH")
        failsAt("SELECT * FROM degrees(flights, 'from', 'to', directed => 1)", "TRUE or FALSE", "1)")
        failsAt("SELECT * FROM centrality(flights, 'from', 'to', samples => 0)", "a whole number from 1", "0)")
        failsAt("SELECT * FROM centrality(flights, 'from', 'to', samples => -2)", "from 1, not '-2'", "-2)")
        failsAt("SELECT * FROM quantities((SELECT 'x' AS a, 'y' AS b, 'z' AS n), a, b, 'x', n)", "The quantity of the link", "quantities")
        failsAt("SELECT * FROM hierarchy((SELECT *, 1 AS \"Level\" FROM staff), 'employee', 'manager')", "have a column 'Level' already", "hierarchy")
        failsAt("SELECT * FROM components(flights, 'from', 'to', nodes => airports)", "are given together", "components")
        failsAt("SELECT * FROM components(flights, 'from', 'to', key => 'code')", "needs nodes", "'code'")
        failsAt("SELECT * FROM components(flights, 'from', 'to', nodes => (SELECT * FROM airports WHERE country = 'US'), key => 'code')", "components: ", "components")
        failsAt("SELECT * FROM components(flights, 'from', 'to' || 'x')", "Expected ',' or ')'", "||")
        failsAt("SELECT * FROM topological_order((SELECT 1 AS a, 2 AS b UNION ALL SELECT 2, 1), a, b)", "topological_order: ", "topological_order")
        failsAt("SELECT * FROM hierarchy((SELECT *, 1 AS level FROM staff), 'employee', 'manager')", "have a column 'level' already", "hierarchy")
        failsAt("SELECT * FROM components(flights, 'from', 'to', nodes => (SELECT code, 1 AS component FROM airports), key => 'code')", "have a column 'component' already", "components")
    }
}
