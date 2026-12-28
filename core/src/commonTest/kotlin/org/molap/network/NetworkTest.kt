/*
 * Copyright (c) 2020 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class)

package org.molap.network

import org.molap.dataframe.AbstractDataFrame
import org.molap.dataframe.AppendableDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.dataFrameOf
import org.molap.dataframe.groupBy
import org.molap.dataframe.innerJoin
import org.molap.dataframe.readValues
import org.molap.dataframe.select
import org.molap.graph.Direction
import org.molap.graph.ExperimentalGraphApi
import org.molap.graph.Graph
import org.molap.graph.IntegrityException
import org.molap.graph.graph
import org.molap.sql.sql
import kotlin.random.Random
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NetworkTest {
    private val airports = columnStoreOf(
        "iata" to dataColumnOf("ZRH", "GVA", "JFK", "HNL", "XXX"),
        "country" to dataColumnOf(String::class, listOf("CH", "CH", "US", "US", null)),
    )
    private val flights = columnStoreOf(
        "origin" to dataColumnOf(String::class, listOf("ZRH", "GVA", "ZRH", "JFK", "JFK", null)),
        "destination" to dataColumnOf("GVA", "ZRH", "JFK", "ZRH", "JFK", "HNL"),
        "passengers" to dataColumnOf(Int::class, listOf(10, 20, 30, null, 5, 7)),
    )

    private fun network(directed: Boolean = true) = networkOf(airports, "iata", flights, "origin", "destination", weight = "passengers", directed = directed)

    private fun DataFrame<*, String, *>.table() = columns().associateWith { readValues(it).toList() }

    private fun edited() = MutableColumnStoreDataFrame(airports) to MutableColumnStoreDataFrame(flights)

    @Test
    fun measuresAsColumnsBesideTheAttributes() {
        val measured = network().nodes {
            degree(into = "links")
            degree(into = "departures", Direction.OUT)
            strength(into = "passengers")
            components(into = "component")
        }
        assertEquals(mapOf(
            "iata" to listOf<Any?>("ZRH", "GVA", "JFK", "HNL", "XXX"),
            "country" to listOf("CH", "CH", "US", "US", null),
            "links" to listOf(4, 2, 2, 0, 0),
            "departures" to listOf(2, 1, 1, 0, 0),
            "passengers" to listOf(60.0, 30.0, 30.0, 0.0, 0.0),
            "component" to listOf(0, 0, 0, 1, 2),
        ), measured.table())
        val parts = measured.groupBy("component").aggregate { count("airports"); sum("passengers") }
        assertEquals(listOf<Any?>(3, 1, 1), parts.readValues("airports").toList())
        assertFailsWith<IllegalArgumentException> { network().nodes { degree(into = "country") }.rowCount }
        assertFailsWith<IllegalArgumentException> { network().nodes { degree(into = "a"); components(into = "a") } }
        assertFailsWith<IllegalArgumentException> { networkOf(airports, "iata", flights, "origin", "destination").nodes { strength(into = "s") }.rowCount }
    }

    @Test
    fun theTablesMustFitTogether() {
        val some = columnStoreOf("iata" to dataColumnOf("ZRH", "JFK"), "country" to dataColumnOf("CH", "US"))
        val missing = assertFailsWith<IntegrityException> { networkOf(some, "iata", flights, "origin", "destination") }
        assertEquals(listOf<Any?>("GVA", "HNL"), missing.keys)
        val twice = columnStoreOf("iata" to dataColumnOf("ZRH", "GVA", "ZRH"))
        assertEquals(listOf<Any?>("ZRH"), assertFailsWith<IntegrityException> { networkOf(twice, "iata", flights, "origin", "destination", missing = MissingNodes.ADD) }.keys)
        val without = columnStoreOf("iata" to dataColumnOf(String::class, listOf("ZRH", null)))
        assertFailsWith<IntegrityException> { networkOf(without, "iata", flights, "origin", "destination", missing = MissingNodes.DROP) }
        assertFailsWith<IllegalArgumentException> { networkOf(airports, "iata", flights, "origin", "destination", weight = "tons") }

        val added = networkOf(some, "iata", flights, "origin", "destination", missing = MissingNodes.ADD)
        assertEquals(mapOf("iata" to listOf<Any?>("ZRH", "JFK", "GVA", "HNL"), "country" to listOf("CH", "US", null, null)), added.nodes.table())
        assertContentEquals(intArrayOf(4, 2, 2, 0), added.graph.degrees())

        val dropped = networkOf(some, "iata", flights, "origin", "destination", missing = MissingNodes.DROP)
        assertEquals(listOf<Any?>("ZRH", "JFK", "JFK"), dropped.links.readValues("origin").toList())
        assertContentEquals(intArrayOf(2, 2), dropped.graph.degrees())
    }

    /** An edit that breaks the network is told when it is read, until it is repaired. */
    @Test
    fun anEditCanBreakAndRepairTheNetwork() {
        val (nodes, links) = edited()
        val network = networkOf(nodes, "iata", links, "origin", "destination", weight = "passengers")
        val measured = network.nodes { degree(into = "links") }
        links.setValueAt(0, "destination", "LHR")
        assertEquals(listOf<Any?>("LHR"), assertFailsWith<IntegrityException> { network.check() }.keys)
        assertFailsWith<IntegrityException> { measured.readValues("links") }
        nodes.setValueAt(4, "iata", "LHR")
        network.check()
        assertEquals(listOf<Any?>(4, 1, 2, 0, 1), measured.readValues("links").toList())
        nodes.setValueAt(3, "iata", "LHR")
        assertFailsWith<IntegrityException> { network.graph.nodeCount }
    }

    @Test
    fun theGraphFollowsTheNetwork() {
        val (nodes, links) = edited()
        val network = networkOf(nodes, "iata", links, "origin", "destination", weight = "passengers")
        assertSame(network.graph, network.graph)
        val measured = network.nodes { degree(into = "links"); strength(into = "passengers") }
        assertEquals(listOf<Any?>(60.0, 30.0, 30.0, 0.0, 0.0), measured.readValues("passengers").toList())
        // a weight
        links.setValueAt(3, "passengers", 100)
        assertEquals(listOf<Any?>(160.0, 30.0, 130.0, 0.0, 0.0), measured.readValues("passengers").toList())
        assertEquals(listOf<Any?>(4, 2, 2, 0, 0), measured.readValues("links").toList())
        // a link
        links.setValueAt(5, "origin", "XXX")
        assertEquals(listOf<Any?>(4, 2, 2, 1, 1), measured.readValues("links").toList())
        // an attribute of a node
        nodes.setValueAt(4, "country", "FR")
        assertEquals("FR", measured.readValues("country")[4])
    }

    @Test
    fun linksBetweenGroupsOfNodes() {
        val between = network().groupNodes("country") { count("flights"); sum("passengers") }
        assertEquals(mapOf(
            "origin" to listOf<Any?>("CH", "CH", "US", "US"),
            "destination" to listOf<Any?>("CH", "US", "CH", "US"),
            "flights" to listOf<Any?>(2, 1, 1, 1),
            "passengers" to listOf<Any?>(30L, 30L, 0L, 5L),
        ), between.table().mapValues { (column, values) -> if (column == "passengers") values.map { (it as Number).toLong() } else values })
        val undirected = network(directed = false).groupNodes("country") { count("flights") }
        assertEquals(mapOf("origin" to listOf<Any?>("CH", "CH", "US"), "destination" to listOf<Any?>("CH", "US", "US"), "flights" to listOf<Any?>(2, 2, 1)), undirected.table())
        // the groups can be a network of their own
        assertEquals(1, networkOfLinks(between, "origin", "destination", "country").graph.componentCount)
        assertFailsWith<IllegalArgumentException> { network().groupNodes("continent") { count("n") } }
    }

    /** Nodes without a value are a group too, and the frame follows both tables. */
    @Test
    fun groupsWithoutAValueAndEdits() {
        val (nodes, links) = edited()
        val between = networkOf(nodes, "iata", links, "origin", "destination").groupNodes("country") { count("flights") }
        links.setValueAt(5, "origin", "XXX")
        assertEquals(listOf<Any?>("CH", "CH", "US", "US", null), between.readValues("origin").toList())
        nodes.setValueAt(2, "country", "CH")
        assertEquals(mapOf("origin" to listOf<Any?>("CH", null), "destination" to listOf<Any?>("CH", "US"), "flights" to listOf<Any?>(5, 1)), between.table())
    }

    /** The ends of the links, not the groups, are what an aggregation reads in their columns. */
    @Test
    fun totalsOfTheEndsOfTheLinks() {
        val between = network().groupNodes("country") {
            count("flights")
            countDistinct("origin", into = "airports")
            first("destination", into = "first")
            custom("all", String::class) { group -> group.readValues("origin").joinToString("") }
            custom("columns", String::class) { group -> group.columns().joinToString("+") }
        }
        assertEquals("origin+destination+passengers", between.readValues("columns").first())
        assertEquals(listOf<Any?>("CH", "CH", "US", "US"), between.readValues("origin").toList())
        assertEquals(listOf<Any?>(2, 1, 1, 1), between.readValues("airports").map { (it as Number).toInt() })
        assertEquals(listOf<Any?>("GVA", "JFK", "ZRH", "JFK"), between.readValues("first").toList())
        assertEquals(listOf<Any?>("ZRHGVA", "ZRH", "JFK", "JFK"), between.readValues("all").toList())
        assertFailsWith<IllegalArgumentException> { network().groupNodes("country") { count("origin") } }
        assertFailsWith<IllegalArgumentException> { network().groupNodes("country") { sum("tons") } }
    }

    /** A custom aggregation reads any column of the links. */
    @Test
    fun customTotalsOfGroups() {
        val between = network().groupNodes("country") { custom("most", Int::class) { group -> group.readValues("passengers").filterNotNull().maxOfOrNull { it as Int } } }
        assertEquals(listOf<Any?>(20, 30, null, 5), between.readValues("most").toList())
    }

    @Test
    fun aNetworkOfLinksAlone() {
        val network = networkOfLinks(flights, "origin", "destination", "airport", weight = "passengers")
        assertEquals(mapOf("airport" to listOf<Any?>("ZRH", "GVA", "JFK", "HNL"), "n" to listOf<Any?>(4, 2, 2, 0)), network.nodes { degree(into = "n") }.table())
    }

    @Test
    fun withoutNodes() {
        val network = network()
        assertEquals(listOf<Any?>("ZRH"), assertFailsWith<IntegrityException> { network.withoutNodes(listOf("ZRH")) }.keys)
        assertEquals(4, network.withoutNodes(listOf("XXX")).graph.nodeCount)
        val rest = network.withoutNodes(listOf("ZRH", "none"), withLinks = true)
        assertEquals(listOf<Any?>("GVA", "JFK", "HNL", "XXX"), rest.nodes.readValues("iata").toList())
        assertEquals(listOf<Any?>("JFK", null), rest.links.readValues("origin").toList())
        assertEquals(4, rest.graph.nodeCount)
    }

    /** A row without one of its ends is no link, but names a node: it stays, unless this one goes. */
    @Test
    fun withoutNodesAndRowsThatAreNoLinks() {
        val network = network()
        assertEquals(6, network.withoutNodes(emptyList(), withLinks = true).links.rowCount)
        assertEquals(6, network.withoutNodes(listOf("XXX"), withLinks = true).links.rowCount)
        assertEquals(5, network.withoutNodes(listOf("HNL"), withLinks = true).links.rowCount)
        assertFailsWith<IntegrityException> { network.withoutNodes(listOf("HNL")) }
    }

    /** Ids of several classes keep their value, which a Double would round. */
    @Test
    fun largeIdsOfSeveralClasses() {
        val large = 9007199254740993L
        val links = columnStoreOf("a" to dataColumnOf(Int::class, listOf(1, 2, 3)), "b" to dataColumnOf(Long::class, listOf(large, large - 1, 1L)))
        val alone = networkOfLinks(links, "a", "b", "id")
        assertEquals(listOf<Any?>(1L, 2L, 3L, large, large - 1), alone.nodes.readValues("id").toList())
        assertEquals(5, networkOf(alone.nodes, "id", alone.links, "a", "b").graph.nodeCount)
        assertEquals(4, alone.withoutNodes(listOf(large), withLinks = true).graph.nodeCount)
        val nodes = columnStoreOf("id" to dataColumnOf(Int::class, listOf(1, 2)))
        val added = networkOf(nodes, "id", links, "a", "b", missing = MissingNodes.ADD)
        assertEquals(listOf<Any?>(1L, 2L, 3L, large, large - 1), added.nodes.readValues("id").toList())
        // with fractions, no class holds them all
        val mixed = networkOfLinks(columnStoreOf("a" to dataColumnOf(Double::class, listOf(0.5)), "b" to dataColumnOf(Long::class, listOf(large))), "a", "b", "id")
        assertEquals(listOf<Any?>(0.5, large), mixed.nodes.readValues("id").toList())
    }

    /** Ids of one class keep it, so that the nodes still join their links. */
    @Test
    fun idsOfOneClassKeepIt() {
        val links = columnStoreOf("a" to dataColumnOf(Double::class, listOf(1.0, 2.0)), "b" to dataColumnOf(Double::class, listOf(2.0, 3.0)))
        assertEquals(2, networkOfLinks(links, "a", "b", "a").nodes.innerJoin(links, "a").rowCount)
        assertEquals(Double::class, networkOfLinks(links, "a", "b", "id").nodes.getColumnClass("id"))
        val some = columnStoreOf("id" to dataColumnOf(Double::class, listOf(1.0, 2.0)))
        assertEquals(some.getColumnClass("id"), networkOf(some, "id", links, "a", "b", missing = MissingNodes.ADD).nodes.getColumnClass("id"))
    }

    /** A missing node is named once, whatever the classes of its key. */
    @Test
    fun aMissingNodeIsNamedOnce() {
        val nodes = columnStoreOf("id" to dataColumnOf(1))
        val links = columnStoreOf("a" to dataColumnOf(Int::class, listOf(1, 7, 7)), "b" to dataColumnOf(Long::class, listOf(7L, 1L, 7L)))
        assertEquals(1, assertFailsWith<IntegrityException> { networkOf(nodes, "id", links, "a", "b") }.keys.size)
    }

    /** A column whose values are not of its class is read as it is, as by the other operations. */
    @Test
    fun valuesOfAnotherClassThanTheirColumn() {
        class Untidy(private val source: DataFrame<Int, String, Any?>) : AbstractDataFrame<Int, String, Any?>() {
            override val rowIndex get() = source.rowIndex
            override val columnIndex get() = source.columnIndex
            override fun getRowClass(row: Int): KClass<*>? = null
            override fun getColumnClass(column: String): KClass<*> = String::class
            override fun getColumnName(column: String): String? = column
            override fun getValueAt(row: Int, column: String): Any? = source.getValueAt(row, column)
        }
        val nodes = Untidy(dataFrameOf("id", "note")(1, "x", "b", 2))
        val links = Untidy(dataFrameOf("a", "b")(1, "b", "b", "b"))
        val network = networkOf(nodes, "id", links, "a", "b")
        assertEquals(mapOf("id" to listOf<Any?>(1, "b"), "note" to listOf("x", 2), "n" to listOf(1, 1)), network.nodes { degree(into = "n") }.table())
        assertEquals(2, networkOfLinks(links, "a", "b", "id").graph.nodeCount)
        assertEquals(2, network.groupNodes("note") { count("n") }.rowCount)
    }

    /** The rows of an SQL result change with its table, and so does the network over it. */
    @Test
    fun overAnSqlResult() {
        val (nodes, links) = edited()
        for (result in listOf(links.sql("SELECT * FROM self WHERE passengers > 9"), links.sql("SELECT * FROM self WHERE passengers > 9").select("origin", "destination", "passengers"))) {
            links.setValueAt(0, "destination", "GVA")
            links.setValueAt(3, "passengers", null)
            val network = networkOf(nodes, "iata", result, "origin", "destination", weight = "passengers")
            val measured = network.nodes { degree(into = "n"); strength(into = "s") }
            assertEquals(listOf<Any?>(3, 2, 1, 0, 0), measured.readValues("n").toList())
            links.setValueAt(0, "destination", "HNL")
            assertEquals(listOf<Any?>(3, 1, 1, 1, 0), measured.readValues("n").toList())
            links.setValueAt(3, "passengers", 100)
            assertEquals(listOf<Any?>(4, 1, 2, 1, 0), measured.readValues("n").toList())
            assertEquals(4, network.graph.linkRows)
        }
    }

    /** A listener that reads during the event sees the network after the change, whole, whichever view tells it. */
    @Test
    fun readDuringTheEvent() {
        fun links() = AppendableDataFrame(listOf("a" to Int::class, "b" to Int::class, "w" to Int::class)).also { for (i in 0 until 10) it.append(listOf(listOf(i, i + 1, i))) }
        fun nodes(ids: IntRange) = AppendableDataFrame(listOf("id" to Int::class)).also { for (i in ids) it.append(listOf(listOf(i))) }
        val some = nodes(0..4)
        val cases = listOf<Pair<AppendableDataFrame<String>, (AppendableDataFrame<String>) -> Network<String>>>(
            links() to { networkOfLinks(it, "a", "b", "id").filterLinks("w > 4") },
            links() to { networkOfLinks(it, "a", "b", "id").filterNodes("id > 4").filterLinks("w > 6") },
            links() to { networkOf(some, "id", it, "a", "b", missing = MissingNodes.ADD).filterLinks("w > 4") },
            links() to { networkOf(some, "id", it, "a", "b", missing = MissingNodes.ADD).filterNodes("id > 4") },
            nodes(0..10) to { networkOf(it, "id", links(), "a", "b", missing = MissingNodes.DROP).filterNodes("id > 4") },
            nodes(0..10) to { networkOf(it, "id", links(), "a", "b", missing = MissingNodes.DROP).filterLinks("w > 4") },
        )
        for ((i, case) in cases.withIndex()) {
            val (table, make) = case
            val network = make(table)
            val measured = network.nodes { degree(into = "n") }
            val between = network.groupNodes("id") { count("n") }
            val seen = ArrayList<Any>()
            fun state() = listOf(measured.table(), between.table(), network.graph.degrees().toList())
            val listener = object : DataFrameListener<Int, String> {
                override fun dataFrameChanged(event: DataFrameEvent<Int, String>) { seen.add(state()) }
            }
            measured.addDataFrameListener(listener)
            between.addDataFrameListener(listener)
            state()
            table.removeFirst(3)
            assertTrue(seen.isNotEmpty(), "Case $i")
            assertEquals(setOf<Any>(state()), seen.toSet(), "Case $i")
        }
    }

    private fun assertSameGraph(expected: Graph, actual: Graph) {
        assertEquals((0 until expected.nodeCount).map { expected.keyOf(it) }, (0 until actual.nodeCount).map { actual.keyOf(it) })
        assertEquals((0 until expected.linkRows).map { expected.from(it) to expected.to(it) }, (0 until actual.linkRows).map { actual.from(it) to actual.to(it) })
        assertContentEquals(expected.degrees(), actual.degrees())
        assertContentEquals(expected.components(), actual.components())
        for (node in 0 until expected.nodeCount) {
            assertContentEquals(expected.neighbors(node, Direction.IN), actual.neighbors(node, Direction.IN))
            assertEquals(node, actual.nodeOf(expected.keyOf(node)))
        }
    }

    /** The graph of a filtered network, made from that of the whole, is that of its tables, after edits too. */
    @Test
    fun filteredAsBuiltAnew() {
        val random = Random(7)
        repeat(60) {
            val n = 2 + random.nextInt(20)
            val nodes = MutableColumnStoreDataFrame(columnStoreOf("id" to dataColumnOf(Int::class, List(n) { it * 3 }), "size" to dataColumnOf(Int::class, List(n) { random.nextInt(10) })))
            val m = 1 + random.nextInt(40)
            fun end() = if (random.nextInt(12) == 0) null else random.nextInt(n) * 3
            val links = MutableColumnStoreDataFrame(columnStoreOf(
                "a" to dataColumnOf(Int::class, List(m) { end() }), "b" to dataColumnOf(Int::class, List(m) { end() }), "w" to dataColumnOf(Int::class, List(m) { random.nextInt(10) }),
            ))
            val network = networkOf(nodes, "id", links, "a", "b", weight = "w")
            val filtered = listOf(
                network.filterLinks("w > 4"),
                network.filterLinks { (it["w"] as Int) > 4 },
                network.filterNodes("size > 3"),
                network.filterNodes { (it["size"] as Int) > 3 }.filterLinks("w > 4"),
                network.filterLinks("w > 4").filterNodes("size > 3"),
            )
            fun check() {
                for (f in filtered) assertSameGraph(networkOf(f.nodes, "id", f.links, "a", "b").graph, f.graph)
                assertSameGraph(filtered[0].graph, filtered[1].graph)
                assertSameGraph(filtered[3].graph, filtered[4].graph)
            }
            check()
            repeat(4) {
                when (random.nextInt(3)) {
                    0 -> links.setValueAt(random.nextInt(m), "w", random.nextInt(10))
                    1 -> links.setValueAt(random.nextInt(m), if (random.nextBoolean()) "a" else "b", end())
                    else -> nodes.setValueAt(random.nextInt(n), "size", random.nextInt(10))
                }
                check()
            }
        }
    }

    /** A filtered network does not number its nodes again. */
    @Test
    fun aFilterKeepsTheNumbersOfTheWhole() {
        val (nodes, links) = edited()
        val network = networkOf(nodes, "iata", links, "origin", "destination")
        val busy = network.filterLinks("passengers > 9")
        assertContentEquals(intArrayOf(3, 2, 1, 0, 0), busy.graph.degrees())
        val structure = busy.graph.snapshot()
        nodes.setValueAt(0, "country", "Swiss")
        links.setValueAt(5, "passengers", 8)
        assertContentEquals(structure.degrees(), busy.graph.degrees())
        links.setValueAt(5, "passengers", 80)
        assertEquals(4, busy.graph.linkRows)
    }
}
