/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class)

package org.molap.examples

import org.molap.dataframe.dataFrameOf
import org.molap.dataframe.groupBy
import org.molap.dataframe.readValues
import org.molap.graph.Direction
import org.molap.graph.ExperimentalGraphApi
import org.molap.graph.IntegrityException
import org.molap.graph.graph
import org.molap.graphfiles.readGraphFile
import org.molap.graphfiles.readGraphml
import org.molap.graphfiles.toGraphml
import org.molap.graphfiles.writeGraphFile
import org.molap.network.MissingNodes
import org.molap.network.networkOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Networks {
    // tag::data[]
    val airports = dataFrameOf("iata", "country")(
        "ZRH", "CH",
        "GVA", "CH",
        "JFK", "US",
        "HNL", "US",
        "OGG", "US",
    )
    val flights = dataFrameOf("origin", "destination", "passengers")(
        "ZRH", "GVA", 120,
        "GVA", "ZRH", 100,
        "ZRH", "JFK", 250,
        "HNL", "OGG", 90,
    )

    val network = networkOf(airports, "iata", flights, "origin", "destination", weight = "passengers")
    // end::data[]

    @Test
    fun measures() {
        // tag::measures[]
        val measured = network.nodes {
            degree(into = "flights")                            // the links of each node
            degree(into = "departures", Direction.OUT)
            strength(into = "passengers")                       // the sum of their weights
            components(into = "part")                           // the connected part it belongs to
        }
        // iata  country  flights  departures  passengers  part
        // ZRH   CH             3           2       470.0     0
        // GVA   CH             2           1       220.0     0
        // JFK   US             1           0       250.0     0
        // HNL   US             1           1        90.0     1
        // OGG   US             1           0        90.0     1

        val parts = measured.groupBy("part").aggregate { count("airports") }    // 3 and 2
        // end::measures[]
        assertEquals(listOf<Any?>(3, 2, 1, 1, 1), measured.valuesOf("flights"))
        assertEquals(listOf<Any?>(2, 1, 0, 1, 0), measured.valuesOf("departures"))
        assertEquals(listOf<Any?>(470.0, 220.0, 250.0, 90.0, 90.0), measured.valuesOf("passengers"))
        assertEquals(listOf<Any?>(0, 0, 0, 1, 1), measured.valuesOf("part"))
        assertEquals(listOf<Any?>(3, 2), parts.valuesOf("airports"))
    }

    @Test
    fun integrity() {
        // tag::integrity[]
        val swiss = dataFrameOf("iata", "country")("ZRH", "CH", "GVA", "CH")

        try {
            networkOf(swiss, "iata", flights, "origin", "destination")
        } catch (e: IntegrityException) {
            println(e.keys)                                     // [HNL, JFK, OGG]
        }
        // the missing airports added, without a country
        val completed = networkOf(swiss, "iata", flights, "origin", "destination", missing = MissingNodes.ADD)
        // or their flights left out
        val domestic = networkOf(swiss, "iata", flights, "origin", "destination", missing = MissingNodes.DROP)
        // end::integrity[]
        assertEquals(listOf<Any?>("HNL", "JFK", "OGG"), assertFailsWith<IntegrityException> { networkOf(swiss, "iata", flights, "origin", "destination") }.keys)
        assertEquals(listOf<Any?>("ZRH", "GVA", "HNL", "JFK", "OGG"), completed.nodes.valuesOf("iata"))
        assertEquals(listOf<Any?>("ZRH", "GVA"), domestic.links.valuesOf("origin"))
    }

    @Test
    fun filters() {
        // tag::filters[]
        val busy = network.filterLinks("passengers >= 100")     // all the airports, the busy flights
        val american = network.filterNodes("country = 'US'")    // these airports, the flights between them

        network.withoutNodes(listOf("JFK"), withLinks = true)   // refused without withLinks, as it has a flight
        // end::filters[]
        assertEquals(3, busy.graph.linkCount)
        assertEquals(5, busy.graph.nodeCount)
        assertEquals(listOf<Any?>("HNL"), american.links.valuesOf("origin"))
        assertFailsWith<IntegrityException> { network.withoutNodes(listOf("JFK")) }
    }

    @Test
    fun groups() {
        // tag::groups[]
        val countries = network.groupNodes("country") {
            count("flights")
            sum("passengers")
        }
        // origin  destination  flights  passengers
        // CH      CH                 2         220
        // CH      US                 1         250
        // US      US                 1          90
        // end::groups[]
        assertEquals(listOf<Any?>("CH", "CH", "US"), countries.valuesOf("origin"))
        assertEquals(listOf<Any?>("CH", "US", "US"), countries.valuesOf("destination"))
        assertEquals(listOf<Any?>(2, 1, 1), countries.valuesOf("flights"))
        assertEquals(listOf(220L, 250L, 90L), countries.valuesOf("passengers").map { (it as Number).toLong() })
    }

    @Test
    fun graph() {
        // tag::graph[]
        val graph = network.graph                               // a view: nothing is computed yet

        val zurich = graph.nodeOf("ZRH")                        // the number of a node: here, its row
        println(graph.neighbors(zurich).map { graph.keyOf(it) })            // [GVA, JFK]
        val passengers = network.links.readValues("passengers")
        graph.forEachLink(zurich, Direction.OUT) { flight, other ->
            println("${passengers[flight]} to ${graph.keyOf(other)}")       // 120 to GVA, 250 to JFK
        }
        println(graph.componentCount)                           // 2
        // end::graph[]
        assertEquals(listOf<Any?>("GVA", "JFK"), graph.neighbors(zurich).map { graph.keyOf(it) })
        assertEquals(2, graph.componentCount)
        assertEquals(listOf("120 to GVA", "250 to JFK"), buildList { graph.forEachLink(zurich, Direction.OUT) { flight, other -> add("${passengers[flight]} to ${graph.keyOf(other)}") } })
    }

    // tag::routes[]
    val places = dataFrameOf("iata", "country")(
        "ZRH", "CH",
        "GVA", "CH",
        "JFK", "US",
        "SFO", "US",
        "HNL", "US",
        "OGG", "US",
    )
    val distances = dataFrameOf("a", "b", "km")(
        "ZRH", "GVA", 230,
        "ZRH", "JFK", 6330,
        "GVA", "JFK", 6200,
        "JFK", "SFO", 4150,
        "JFK", "HNL", 8020,
        "SFO", "HNL", 3850,
        "HNL", "OGG", 160,
    )
    val routes = networkOf(places, "iata", distances, "a", "b", directed = false)
    // end::routes[]

    @Test
    fun paths() {
        // tag::paths[]
        val shortest = routes.shortestPath("GVA", "OGG", length = "km")     // the links of the way, in its order
        // a    b      km
        // GVA  JFK  6200
        // JFK  SFO  4150
        // SFO  HNL  3850
        // HNL  OGG   160
        val fewest = routes.shortestPath("GVA", "OGG")          // GVA to JFK, JFK to HNL, HNL to OGG

        val around = routes.neighbors("ZRH", hops = 2, into = "stops")
        // iata  country  stops
        // GVA   CH           1
        // JFK   US           1
        // SFO   US           2
        // HNL   US           2
        val far = routes.nodes { distance("ZRH", into = "km", length = "km") }      // 0, 230, 6330, 10480, 14330, 14490
        // end::paths[]
        assertEquals(listOf<Any?>("GVA", "JFK", "SFO", "HNL"), shortest.valuesOf("a"))
        assertEquals(listOf<Any?>("JFK", "HNL", "OGG"), fewest.valuesOf("b"))
        assertEquals(listOf<Any?>("GVA", "JFK", "SFO", "HNL"), around.valuesOf("iata"))
        assertEquals(listOf<Any?>(1, 1, 2, 2), around.valuesOf("stops"))
        assertEquals(listOf<Any?>(0.0, 230.0, 6330.0, 10480.0, 14330.0, 14490.0), far.valuesOf("km"))
    }

    @Test
    fun importance() {
        // tag::importance[]
        val important = routes.nodes {
            pageRank(into = "rank")
            betweenness(into = "between")                       // the share of the shortest ways that pass through
            closeness(into = "near")                            // the mean of 1 / distance from the others
            cores(into = "core")
            communities(into = "community")
        }
        // iata  country  rank  between  near  core  community
        // ZRH   CH       0.14      0.0  0.67     2          0
        // GVA   CH       0.14      0.0  0.67     2          0
        // JFK   US       0.27      0.6  0.90     2          0
        // SFO   US       0.14      0.0  0.70     2          1
        // HNL   US       0.22      0.4  0.80     2          1
        // OGG   US       0.09      0.0  0.53     1          1

        val critical = routes.links { betweenness(into = "share") }     // of the links: 0.4 from JFK to HNL

        val summary = routes.graph.summary()
        println(summary.density)                                // 0.466…
        println(summary.transitivity)                           // 0.5
        println(routes.graph.centrality().diameter)             // 3
        // end::importance[]
        fun rounded(column: String) = important.valuesOf(column).map { kotlin.math.round((it as Double) * 100) / 100 }
        assertEquals(listOf(0.14, 0.14, 0.27, 0.14, 0.22, 0.09), rounded("rank"))
        assertEquals(listOf(0.0, 0.0, 0.6, 0.0, 0.4, 0.0), rounded("between"))
        assertEquals(listOf(0.67, 0.67, 0.9, 0.7, 0.8, 0.53), rounded("near"))
        assertEquals(listOf<Any?>(2, 2, 2, 2, 2, 1), important.valuesOf("core"))
        assertEquals(listOf<Any?>(0, 0, 0, 1, 1, 1), important.valuesOf("community"))
        assertEquals(0.4, critical.valuesOf("share")[4] as Double, 1e-12)
        assertEquals(7 / 15.0, summary.density, 1e-12)
        assertEquals(0.5, summary.transitivity, 1e-12)
        assertEquals(3, routes.graph.centrality().diameter)
    }

    @Test
    fun orders() {
        // tag::orders[]
        val tasks = dataFrameOf("task", "days")("design", 5, "build", 10, "manual", 4, "test", 3, "release", 1)
        val order = dataFrameOf("first", "then")(
            "design", "build",
            "design", "manual",
            "build", "test",
            "test", "release",
            "manual", "release",
        )
        val plan = networkOf(tasks, "task", order, "first", "then")

        val critical = plan.criticalPath("days", into = "done")
        // task     days  done
        // design      5   5.0
        // build      10  15.0
        // test        3  18.0
        // release     1  19.0
        val placed = plan.nodes { topologicalOrder(into = "place") }    // each task after those before it
        // end::orders[]
        assertEquals(listOf<Any?>("design", "build", "test", "release"), critical.valuesOf("task"))
        assertEquals(listOf<Any?>(5.0, 15.0, 18.0, 19.0), critical.valuesOf("done"))
        assertEquals(listOf<Any?>(0, 1, 2, 3, 4), placed.valuesOf("place"))
    }

    @Test
    fun files() {
        val file = java.io.File.createTempFile("flights", ".gexf")
        try {
            // tag::files[]
            val network = networkOf(airports, "iata", flights, "origin", "destination", weight = "passengers")

            // with the measures as attributes, for Gephi
            val measured = network.nodes { pageRank(into = "rank"); communities(into = "community") }
            networkOf(measured, "iata", flights, "origin", "destination", weight = "passengers").writeGraphFile(file)
            val graphml = network.toGraphml()                       // a text, on every platform

            val read = readGraphFile(file)                          // by its extension, or readGexf(text)
            println(read.nodes.columns().toList())                  // [Id, Label, …, rank, community]
            println(read.isDirected)                                // true
            val again = read.network()                              // its weight in the column Weight
            // end::files[]
            assertEquals(listOf("rank", "community"), read.nodes.columns().toList().takeLast(2))
            assertEquals(listOf("Id", "Label"), read.nodes.columns().toList().take(2))
            assertTrue(read.isDirected)
            assertEquals("Weight", read.weight)
            assertEquals(network.graph.linkCount, again.graph.linkCount)
            assertEquals(network.graph.nodeCount, readGraphml(graphml).network().graph.nodeCount)
        } finally {
            file.delete()
        }
    }

    @Test
    fun linksAlone() {
        // tag::links-alone[]
        val graph = flights.graph("origin", "destination")      // the nodes are those that occur
        println(graph.nodeCount)                                // 5
        println(graph.degrees().toList())                       // [3, 2, 1, 1, 1]
        // end::links-alone[]
        assertEquals(5, graph.nodeCount)
        assertEquals(listOf("ZRH", "GVA", "HNL", "JFK", "OGG"), (0 until 5).map { graph.keyOf(it) })
        assertEquals(listOf(3, 2, 1, 1, 1), graph.degrees().toList())
    }
}
