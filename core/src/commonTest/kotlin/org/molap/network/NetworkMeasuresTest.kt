/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class)

package org.molap.network

import org.molap.dataframe.DataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.filter
import org.molap.dataframe.readValues
import org.molap.graph.Direction
import org.molap.graph.ExperimentalGraphApi
import org.molap.graph.IntegrityException
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The measures and the ways of a network, as tables that follow it. */
class NetworkMeasuresTest {
    private val airports = columnStoreOf(
        "iata" to dataColumnOf("ZRH", "GVA", "JFK", "SFO", "HNL", "XXX"),
        "city" to dataColumnOf("Zurich", "Geneva", "New York", "San Francisco", "Honolulu", null),
    )
    private val flights = columnStoreOf(
        "from" to dataColumnOf("ZRH", "ZRH", "GVA", "JFK", "SFO", "ZRH", "ZRH"),
        "to" to dataColumnOf("GVA", "JFK", "JFK", "SFO", "HNL", "SFO", "ZRH"),
        "km" to dataColumnOf(Int::class, listOf(230, 6_330, 6_200, 4_150, 3_850, null, 5)),
        "people" to dataColumnOf(Int::class, listOf(10, 40, 20, 50, 30, 5, 1)),
    )
    private val network = networkOf(airports, "iata", flights, "from", "to", weight = "people")

    private fun DataFrame<*, String, *>.values(column: String): List<Any?> = readValues(column).toList()

    private fun assertClose(expected: List<Double>, actual: List<Any?>) {
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertEquals(expected[i], actual[i] as Double, 1e-12, "[$i] of $actual")
    }

    @Test
    fun neighborsAndWays() {
        val around = network.neighbors("ZRH", hops = 2, into = "stops")
        assertEquals(listOf("iata", "city", "stops"), around.columns().toList())
        assertEquals(listOf<Any?>("GVA", "JFK", "SFO", "HNL"), around.values("iata"))
        assertEquals(listOf<Any?>(1, 1, 1, 2), around.values("stops"))
        assertEquals(listOf<Any?>("JFK", "ZRH"), network.neighbors("GVA", into = "n").values("iata").sortedBy { it.toString() })
        assertEquals(listOf<Any?>("JFK"), network.neighbors("GVA", direction = Direction.OUT, into = "n").values("iata"))
        assertEquals(listOf<Any?>("ZRH", "SFO"), network.neighbors("GVA", "JFK", into = "n").values("iata"))
        assertEquals(0, network.neighbors("XXX", hops = 9, into = "n").rowCount)

        // the flight without a distance is on no way by distance, but the shortest by stops
        val way = network.shortestPath("ZRH", "HNL", length = "km")
        assertEquals(listOf<Any?>("ZRH", "JFK", "SFO"), way.values("from"))
        assertEquals(listOf<Any?>(6_330, 4_150, 3_850), way.values("km"))
        assertEquals(listOf<Any?>("ZRH", "SFO"), network.shortestPath("ZRH", "HNL").values("from"))
        assertEquals(0, network.shortestPath("HNL", "ZRH").rowCount)
        assertEquals(0, network.shortestPath("ZRH", "ZRH").rowCount)

        val far = network.nodes { distance("ZRH", into = "km", length = "km"); distance("HNL", into = "back", direction = Direction.IN) }
        assertEquals(listOf<Any?>(0.0, 230.0, 6_330.0, 10_480.0, 14_330.0, null), far.values("km"))
        assertEquals(listOf<Any?>(2.0, 3.0, 2.0, 1.0, 0.0, null), far.values("back"))
    }

    /** Without directions a link is followed from either of its nodes: its keys are given in the order of the way. */
    @Test
    fun wayAgainstTheLinks() {
        val both = networkOf(airports, "iata", flights, "from", "to", directed = false)
        val way = both.shortestPath("HNL", "GVA", length = "km")
        assertEquals(listOf<Any?>("HNL", "SFO", "JFK"), way.values("from"))
        assertEquals(listOf<Any?>("SFO", "JFK", "GVA"), way.values("to"))
        assertEquals(listOf<Any?>(3_850, 4_150, 6_200), way.values("km"))
    }

    @Test
    fun measuresAsColumns() {
        val nodes = network.nodes {
            pageRank(into = "rank"); pageRank(into = "near GVA", from = listOf("GVA"))
            betweenness(into = "between"); betweenness(into = "between by km", length = "km"); closeness(into = "close", length = "km")
            cores(into = "core"); triangles(into = "triangles"); clustering(into = "clustering"); strongComponents(into = "strong")
            louvain(into = "community"); topologicalOrder(into = "place"); longestWay(into = "links before"); longestWay(into = "km before", length = "km")
        }
        assertEquals(1.0, nodes.values("rank").sumOf { it as Double }, 1e-9)
        assertEquals(0.0, nodes.values("near GVA")[0])
        assertTrue(nodes.values("near GVA").let { (it[1] as Double) > (it[5] as Double) })
        // ZRH and GVA to HNL, JFK to HNL, all through SFO; GVA to SFO and to HNL through JFK
        assertClose(listOf(0.0, 0.0, 2 / 20.0, 3 / 20.0, 0.0, 0.0), nodes.values("between"))
        assertClose(listOf(0.0, 0.0, 4 / 20.0, 3 / 20.0, 0.0, 0.0), nodes.values("between by km"))
        assertEquals((1.0 / 230) / 5, nodes.values("close")[1] as Double, 1e-12)
        assertEquals(listOf<Any?>(2, 2, 2, 2, 1, 0), nodes.values("core"))
        assertEquals(listOf("2", "1", "2", "1", "0", "0"), nodes.values("triangles").map { it.toString() })
        assertClose(listOf(2 / 3.0, 1.0, 2 / 3.0, 1 / 3.0, 0.0, 0.0), nodes.values("clustering"))
        assertEquals(listOf<Any?>(0, 1, 2, 3, 4, 5), nodes.values("strong"))
        assertEquals(listOf<Any?>(0.0, 1.0, 2.0, 3.0, 4.0, 0.0), nodes.values("links before"))
        assertEquals(listOf<Any?>(0, 2, 3, 4, 5, 1), nodes.values("place"))
        assertEquals(network.graph.louvain(doubleArrayOf(10.0, 40.0, 20.0, 50.0, 30.0, 5.0, 1.0)).groups.toList(), nodes.values("community"))

        val people = doubleArrayOf(10.0, 40.0, 20.0, 50.0, 30.0, 5.0, 1.0)
        val communities = network.nodes { communities(into = "all"); communities(into = "small", resolution = 4.0); communities(into = "by km", weight = "km") }
        assertEquals(network.graph.communities(people).groups.toList(), communities.values("all"))
        assertEquals(network.graph.communities(people, 4.0).groups.toList(), communities.values("small"))
        assertTrue(communities.values("small").distinct().size > communities.values("all").distinct().size)
        assertFailsWith<IllegalArgumentException> { network.nodes { communities(into = "c", resolution = 0.0) } }

        val sampled = network.nodes { betweenness(into = "b", samples = 3); closeness(into = "c", length = "km", samples = 2) }
        assertEquals(network.graph.centrality(samples = 3).betweenness.toList(), sampled.values("b"))
        assertTrue(sampled.values("b") != nodes.values("between"))
        assertTrue(sampled.values("c") != nodes.values("close"))
        assertEquals(network.graph.centrality(samples = 3).linkBetweenness.toList(), network.links { betweenness(into = "b", samples = 3) }.values("b"))

        val links = network.links { betweenness(into = "share"); betweenness(into = "share by km", length = "km") }
        assertEquals(listOf("from", "to", "km", "people", "share", "share by km"), links.columns().toList())
        assertClose(listOf(1, 1, 3, 4, 4, 2, 0).map { it / 30.0 }, links.values("share"))
        assertEquals(0.0, links.values("share by km")[5])
    }

    @Test
    fun tasks() {
        val tasks = columnStoreOf("task" to dataColumnOf("plan", "build", "test", "write", "ship"), "days" to dataColumnOf(Int::class, listOf(2, 5, 3, 4, null)))
        val before = MutableColumnStoreDataFrame(columnStoreOf(
            "first" to dataColumnOf("plan", "build", "plan", "test", "write"), "then" to dataColumnOf("build", "test", "write", "ship", "ship"),
            "wait" to dataColumnOf(Int::class, listOf(0, 0, null, 0, 7)),
        ))
        val plan = networkOf(tasks, "task", before, "first", "then")
        val critical = plan.criticalPath("days", into = "done")
        assertEquals(listOf<Any?>("plan", "build", "test", "ship"), critical.values("task"))
        assertEquals(listOf<Any?>(2.0, 7.0, 10.0, 10.0), critical.values("done"))
        assertEquals(listOf<Any?>("plan", "write", "ship"), plan.criticalPath("days", "wait", into = "done").values("task"))
        assertEquals(listOf<Any?>("plan", "build", "test", "ship"), plan.criticalPath(into = "n").values("task"))
        assertEquals(listOf<Any?>(2.0, 7.0, 10.0, 6.0, 10.0), plan.nodes { longestWay(into = "done", duration = "days") }.values("done"))
        // it follows the network: a circle is told when it is read
        before.setValueAt(2, "then", "plan")
        before.setValueAt(4, "then", "plan")
        // write leads back to plan, which no longer leads to it: no circle yet
        assertEquals(listOf<Any?>("write", "plan", "build", "test", "ship"), critical.values("task"))
        before.setValueAt(3, "then", "write")
        assertTrue(assertFailsWith<IntegrityException> { critical.rowCount }.keys.containsAll(listOf("plan", "build", "test", "write")))
        assertFailsWith<IntegrityException> { plan.nodes { topologicalOrder(into = "place") }.rowCount }
    }

    /** After an edit, also for a listener that reads during its event, and for a filtered network. */
    @Test
    fun followTheNetwork() {
        val links = MutableColumnStoreDataFrame(flights)
        val live = networkOf(airports, "iata", links, "from", "to")
        val way = live.shortestPath("ZRH", "HNL", length = "km")
        val around = live.neighbors("ZRH", into = "n")
        val ranks = live.nodes { pageRank(into = "rank"); betweenness(into = "between", length = "km") }
        val shares = live.links { betweenness(into = "share", length = "km") }
        fun state() = listOf(way.values("from"), around.values("iata"), ranks.values("rank"), ranks.values("between"), shares.values("share"))
        val before = state()
        var during: List<List<Any?>>? = null
        val listener = object : DataFrameListener<Any?, Any?> {
            override fun dataFrameChanged(event: DataFrameEvent<Any?, Any?>) { during = state() }
        }
        @Suppress("UNCHECKED_CAST")
        (links as DataFrame<Any?, Any?, Any?>).addDataFrameListener(listener)
        links.setValueAt(5, "km", 9_400)
        assertEquals(listOf<Any?>("ZRH", "SFO"), way.values("from"))
        assertEquals(state(), during)
        assertTrue(before[3] != ranks.values("between"))
        assertEquals(before[2], ranks.values("rank"))
        val short = live.filterLinks("km < 7000")
        assertEquals(listOf<Any?>("ZRH", "JFK", "SFO"), short.shortestPath("ZRH", "HNL", length = "km").values("from"))
        assertEquals(listOf<Any?>("GVA", "JFK"), short.neighbors("ZRH", into = "n").values("iata"))
        links.setValueAt(5, "km", null)
        assertEquals(before, state())
    }

    /** What takes long is computed once for several columns, and not again for an edit of another column. */
    @Test
    fun longMeasuresAreKept() {
        val nodes = MutableColumnStoreDataFrame(airports)
        val links = MutableColumnStoreDataFrame(flights)
        val live = networkOf(nodes, "iata", links, "from", "to", weight = "people")
        val measured = live.nodes {
            betweenness(into = "a"); betweenness(into = "a km", length = "km"); closeness(into = "b"); closeness(into = "b km", length = "km")
            louvain(into = "c"); louvain(into = "d")
        }
        val shares = live.links { betweenness(into = "a"); betweenness(into = "a km", length = "km") }
        measured.rowCount
        shares.rowCount
        assertEquals(3, live.graph.computations)
        nodes.setValueAt(0, "city", "Zuerich")
        assertEquals("Zuerich", measured.values("city")[0])
        shares.rowCount
        assertEquals(3, live.graph.computations)
        links.setValueAt(0, "people", 11)
        measured.rowCount
        assertEquals(4, live.graph.computations)
        links.setValueAt(0, "to", "HNL")
        measured.rowCount
        assertEquals(3, live.graph.computations)
    }

    @Test
    fun communitiesAreKeptAndByTheirWeight() {
        val nodes = MutableColumnStoreDataFrame(columnStoreOf("id" to dataColumnOf(1, 2, 3, 4), "name" to dataColumnOf("a", "b", "c", "d")))
        val links = columnStoreOf("from" to dataColumnOf(1, 2, 3, 4), "to" to dataColumnOf(2, 3, 4, 1), "x" to dataColumnOf(9, 1, 9, 1), "y" to dataColumnOf(1, 9, 1, 9))
        val square = networkOf(nodes, "id", links, "from", "to", weight = "x")
        val found = square.nodes {
            communities(into = "by x"); communities(into = "by y", weight = "y")
            for (i in 2..6) communities(into = "at $i", resolution = i * 0.5)
            communities(into = "again", resolution = 1.0)
        }
        assertEquals(listOf<Any?>(0, 0, 1, 1), found.values("by x"))
        assertEquals(listOf<Any?>(0, 1, 1, 0), found.values("by y"))
        assertEquals(6, square.graph.computations)
        nodes.setValueAt(0, "name", "e")
        assertEquals("e", found.values("name")[0])
        assertEquals(listOf<Any?>(0, 0, 1, 1), found.values("again"))
        assertEquals(6, square.graph.computations)
    }

    /** A view given to a network chooses its rows by itself: an edit of the other table does not make it choose again. */
    @Test
    fun rowsOfAnotherTableStay() {
        val nodes = MutableColumnStoreDataFrame(airports)
        var least = 10
        val busy = flights.filter { (it["people"] as Int) >= least }
        val strengths = networkOf(nodes, "iata", busy, "from", "to", weight = "people").nodes { strength(into = "s") }
        val before = strengths.values("s")
        least = 30
        nodes.setValueAt(0, "city", "Zuerich")
        assertEquals(before, strengths.values("s"))
        assertEquals(5, busy.rowCount)

        val links = MutableColumnStoreDataFrame(flights)
        var isKept = true
        val some = airports.filter { isKept }
        val degrees = networkOf(some, "iata", links, "from", "to").filterLinks("km < 7000").nodes { degree(into = "n") }
        assertEquals(6, degrees.rowCount)
        isKept = false
        links.setValueAt(0, "km", 231)
        assertEquals(6, degrees.rowCount)
        assertEquals(6, some.rowCount)
    }

    /** The nodes of links that are not there have the class of the ends. */
    @Test
    fun keysOfNoLinks() {
        fun keys(a: KClass<*>, b: KClass<*>, rows: Int) =
            networkOfLinks(columnStoreOf("a" to dataColumnOf(a, List(rows) { null }), "b" to dataColumnOf(b, List(rows) { null })), "a", "b", "id").nodes.getColumnClass("id")
        for (rows in 0..1) {
            assertEquals(Int::class, keys(Int::class, Int::class, rows))
            assertEquals(Long::class, keys(Int::class, Long::class, rows))
            assertEquals(Double::class, keys(Int::class, Double::class, rows))
            assertEquals(String::class, keys(String::class, String::class, rows))
            assertEquals(Any::class, keys(String::class, Int::class, rows))
        }
    }

    @Test
    fun whatIsRefused() {
        assertFailsWith<IllegalArgumentException> { network.nodes { strength(into = "s", weight = "miles") } }
        assertFailsWith<IllegalArgumentException> { networkOf(airports, "iata", flights, "from", "to").nodes { strength(into = "s") } }
        val texts = MutableColumnStoreDataFrame(flights).also { it.setValueAt(1, "people", "forty") }
        assertTrue("row 1 is not a number: forty" in assertFailsWith<IllegalArgumentException> {
            networkOf(airports, "iata", texts, "from", "to", weight = "people").nodes { strength(into = "s") }.rowCount
        }.message!!)
        assertTrue("LHR" in assertFailsWith<IllegalArgumentException> { network.shortestPath("ZRH", "LHR").rowCount }.message!!)
        assertFailsWith<IllegalArgumentException> { network.neighbors("LHR", into = "n").rowCount }
        assertFailsWith<IllegalArgumentException> { network.nodes { distance("LHR", into = "n") }.rowCount }
        assertFailsWith<IllegalArgumentException> { network.shortestPath("ZRH", "HNL", length = "miles") }
        assertFailsWith<IllegalArgumentException> { network.neighbors("ZRH", into = "city") }
        assertFailsWith<IllegalArgumentException> { network.nodes { betweenness(into = "b", length = "miles") } }
        assertFailsWith<IllegalArgumentException> { network.links { betweenness(into = "km") } }
        assertTrue("not a number" in assertFailsWith<IllegalArgumentException> { network.shortestPath("ZRH", "HNL", length = "to").rowCount }.message!!)
        val undirected = networkOf(airports, "iata", flights, "from", "to", directed = false)
        assertFailsWith<IllegalArgumentException> { undirected.criticalPath(into = "n") }
    }
}
