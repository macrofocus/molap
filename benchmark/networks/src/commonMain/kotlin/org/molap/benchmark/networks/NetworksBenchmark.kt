/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class)

package org.molap.benchmark.networks

import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.graph.Centrality
import org.molap.graph.ExperimentalGraphApi
import org.molap.graph.Graph
import org.molap.network.networkOf
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/*
 * The algorithms on networks of MOLAP, the same program on every platform (README.md). Each line of the output is the operation, the
 * median of its times in milliseconds and a number that tells whether the result is the same everywhere, with tabs between.
 */

/** Random numbers that igraph_benchmark.py draws too. */
private class Numbers(private var state: Long = 108L) {
    fun next(until: Int): Int {
        state = (state * 1103515245L + 12345L) and 0x7fffffffL
        return ((state * until) shr 31).toInt()
    }
}

/** Nodes of which some have many links: two of three links lead where an earlier one does. */
private class Links(val nodes: Int, count: Int) {
    val from = IntArray(count)
    val to = IntArray(count)
    val lengths = DoubleArray(count)
    val nodeTable: ColumnStoreDataFrame<Int, String>
    val table: ColumnStoreDataFrame<Int, String>

    init {
        val numbers = Numbers()
        for (i in 0 until count) {
            from[i] = numbers.next(nodes)
            to[i] = if (i < nodes || numbers.next(3) == 0) numbers.next(nodes) else to[numbers.next(i)]
            lengths[i] = 1.0 + numbers.next(100)
        }
        nodeTable = columnStoreOf("id" to dataColumnOf(*Array(nodes) { it }))
        table = columnStoreOf("from" to dataColumnOf(*from.toTypedArray()), "to" to dataColumnOf(*to.toTypedArray()))
    }

    /** A new graph, which has computed nothing but the links of each node. */
    fun graph(): Graph = networkOf(nodeTable, "id", table, "from", "to", directed = false).graph.also { it.neighbors(0) }
}

private fun <T> measure(name: String, before: () -> T, work: (T) -> Double) {
    val times = ArrayList<Duration>()
    var check = 0.0
    var total = Duration.ZERO
    // one to warm up, then five, or three if they are slow
    while (times.size < 4 || times.size == 5 || (times.size == 4 && total < 30.seconds)) {
        val start = before()
        val mark = TimeSource.Monotonic.markNow()
        check = work(start)
        val time = mark.elapsedNow()
        times.add(time)
        total += time
    }
    val sorted = times.drop(1).sorted()
    println("$name\t${sorted[sorted.size / 2].inWholeMicroseconds / 1000.0}\t$check")
}

/** Told apart by the last digit of any number: the bits, in a Double that every platform prints alike. */
private fun bits(centrality: Centrality): Double {
    var hash = 17L
    for (measure in listOf(centrality.betweenness, centrality.linkBetweenness, centrality.closeness)) for (value in measure) hash = hash * 31 + value.toRawBits()
    return ((hash xor (hash ushr 32)) and 0xffffffffL).toDouble()
}

private fun hash(groups: IntArray): Double {
    var hash = 17
    for (group in groups) hash = hash * 31 + group
    return hash.toDouble()
}

/** Measures the algorithms on 100,000 nodes with a million links, and the exact betweenness on a tenth of both. */
fun main() {
    val large = Links(100_000, 1_000_000)
    val small = Links(10_000, 100_000)
    measure("Network from two tables", {}) { large.graph().neighborCounts().sum().toDouble() }
    measure("Components", large::graph) { hash(it.components()) }
    measure("PageRank", large::graph) { it.pageRank().ranks.max() }
    measure("Triangles and clustering", large::graph) { it.clustering().sum() }
    measure("Cores", large::graph) { hash(it.cores()) }
    measure("Communities (Leiden)", large::graph) { hash(it.communities().groups) }
    measure("Communities (Louvain)", large::graph) { hash(it.louvain().groups) }
    measure("Distances from a node, by length", large::graph) { it.distances(0, large.lengths).filter { d -> d < Double.POSITIVE_INFINITY }.sum() }
    measure("Betweenness, 100 of the nodes", large::graph) { bits(it.centralityComputation(samples = 100).run()) }
    measure("Betweenness, 10,000 nodes", small::graph) { bits(it.centralityComputation().run()) }
    measure("Betweenness by length, 10,000 nodes", small::graph) { bits(it.centralityComputation(small.lengths).run()) }
}
