/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class, InternalMolapApi::class)

package org.molap.graph

import org.molap.dataframe.InternalMolapApi
import org.molap.dataframe.ParallelGroups
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The measures of a graph against their definitions, computed the slow way, on random graphs with links that are there
 * several times, links from a node to itself and rows that are no link; and against NetworkX 3.7 on Zachary's karate club.
 */
class MeasuresTest {
    private class Case(val n: Int, val directed: Boolean, val from: IntArray, val to: IntArray, val lengths: DoubleArray, val weights: DoubleArray) {
        val graph = graphOfNumbers(n, from, to, directed)

        /** Each link as it can be followed: from, to, link. */
        val steps = from.indices.filter { from[it] >= 0 && from[it] != to[it] }.flatMap { link ->
            listOf(Triple(from[link], to[link], link)) + if (directed) emptyList() else listOf(Triple(to[link], from[link], link))
        }

        fun linked(a: Int, b: Int) = steps.any { (x, y, _) -> (x == a && y == b) || (x == b && y == a) }

        /** The lengths of the shortest ways between all the nodes (Floyd and Warshall). */
        fun distances(length: (Int) -> Double): Array<DoubleArray> {
            val d = Array(n) { a -> DoubleArray(n) { b -> if (a == b) 0.0 else Double.POSITIVE_INFINITY } }
            for ((a, b, link) in steps) d[a][b] = minOf(d[a][b], length(link))
            for (k in 0 until n) for (a in 0 until n) for (b in 0 until n) d[a][b] = minOf(d[a][b], d[a][k] + d[k][b])
            return d
        }
    }

    private fun cases(rounds: Int, seed: Int = 5, work: (Case, Random) -> Unit) {
        val random = Random(seed)
        try {
            repeat(rounds) { round ->
                // in one part and in several
                ParallelGroups.forced = round % 3 == 2
                val n = random.nextInt(0, 13)
                val m = if (n == 0) 0 else random.nextInt(0, 30)
                val from = IntArray(m) { random.nextInt(n) }
                val to = IntArray(m) { random.nextInt(n) }
                for (link in 0 until m) if (random.nextInt(12) == 0) { from[link] = -1; to[link] = -1 }
                // whole numbers: many ways of the same length, compared exactly
                work(Case(n, round % 2 == 0, from, to, DoubleArray(m) { if (random.nextInt(15) == 0) Double.POSITIVE_INFINITY else random.nextInt(1, 5).toDouble() }, DoubleArray(m) { random.nextInt(0, 9) / 4.0 }), random)
            }
        } finally {
            ParallelGroups.forced = false
        }
    }

    private fun assertClose(expected: DoubleArray, actual: DoubleArray, what: String, tolerance: Double = 1e-9) {
        assertEquals(expected.size, actual.size, what)
        for (i in expected.indices) assertTrue(expected[i] == actual[i] || abs(expected[i] - actual[i]) <= tolerance, "$what [$i]: ${expected[i]} expected, was ${actual[i]}")
    }

    @Test
    fun waysAndDistances() = cases(300) { case, random ->
        val byNumber = case.distances { 1.0 }
        val byLength = case.distances { case.lengths[it] }
        for (a in 0 until case.n) {
            assertClose(byNumber[a], case.graph.distances(a), "links from $a", 0.0)
            assertClose(byLength[a], case.graph.distances(a, case.lengths), "lengths from $a", 0.0)
            assertClose(DoubleArray(case.n) { byLength[it][a] }, case.graph.distances(a, case.lengths, Direction.IN), "lengths to $a", 0.0)
            val b = random.nextInt(case.n)
            for ((distances, lengths) in listOf(byNumber to null, byLength to case.lengths)) {
                val path = case.graph.shortestPath(a, b, lengths)
                if (distances[a][b] == Double.POSITIVE_INFINITY) { assertNull(path); continue }
                assertNotNull(path)
                assertEquals(distances[a][b], path.length)
                assertEquals(a, path.nodes.first())
                assertEquals(b, path.nodes.last())
                assertEquals(path.nodes.size - 1, path.links.size)
                for (i in path.links.indices) assertTrue(Triple(path.nodes[i], path.nodes[i + 1], path.links[i]) in case.steps)
                assertEquals(path.length, path.links.sumOf { lengths?.get(it) ?: 1.0 })
            }
            val limit = random.nextInt(4)
            val starts = intArrayOf(a, b, a)
            val expected = IntArray(case.n) { node -> minOf(byNumber[a][node], byNumber[b][node]).let { if (it > limit) -1 else it.toInt() } }
            assertContentEquals(expected, case.graph.hops(*starts, limit = limit))
        }
    }

    @Test
    fun centrality() = cases(300, seed = 6) { case, _ ->
        for (lengths in listOf(null, case.lengths)) {
            val length = { link: Int -> lengths?.get(link) ?: 1.0 }
            val d = case.distances(length)
            // a link of no length is no way through
            val hops = case.distances { if (length(it) == Double.POSITIVE_INFINITY) Double.POSITIVE_INFINITY else 1.0 }
            val n = case.n
            // the number of shortest ways from a node to another, by the last link of each
            val ways = Array(n) { a ->
                val counts = DoubleArray(n)
                counts[a] = 1.0
                for (b in (0 until n).filter { it != a && d[a][it] != Double.POSITIVE_INFINITY }.sortedBy { d[a][it] }) {
                    counts[b] = case.steps.filter { (x, y, link) -> y == b && d[a][x] + length(link) == d[a][b] }.sumOf { counts[it.first] }
                }
                counts
            }
            val nodes = DoubleArray(n)
            val links = DoubleArray(case.from.size)
            for (a in 0 until n) for (b in 0 until n) {
                if (a == b || d[a][b] == Double.POSITIVE_INFINITY) continue
                for (v in 0 until n) if (v != a && v != b && d[a][v] + d[v][b] == d[a][b]) nodes[v] += ways[a][v] * ways[v][b] / ways[a][b]
                for ((x, y, link) in case.steps) if (length(link) != Double.POSITIVE_INFINITY && d[a][x] + length(link) + d[y][b] == d[a][b]) links[link] += ways[a][x] * ways[y][b] / ways[a][b]
            }
            val result = case.graph.centrality(lengths)
            assertClose(DoubleArray(n) { if (n > 2) nodes[it] / ((n - 1.0) * (n - 2.0)) else 0.0 }, result.betweenness, "betweenness")
            assertClose(DoubleArray(links.size) { if (n < 2) 0.0 else links[it] / (n * (n - 1.0)) }, result.linkBetweenness, "betweenness of the links")
            assertClose(DoubleArray(n) { b -> if (n < 2) 0.0 else (0 until n).filter { it != b }.sumOf { 1.0 / d[it][b] } / (n - 1) }, result.closeness, "closeness")
            val found = hops.indices.flatMap { a -> hops[a].filterIndexed { b, it -> a != b && it != Double.POSITIVE_INFINITY } }
            assertEquals(found.maxOrNull()?.toInt() ?: 0, result.diameter)
            if (found.isEmpty()) assertTrue(result.meanPathLength.isNaN()) else assertEquals(found.average(), result.meanPathLength, 1e-12)
            assertEquals(false, result.isSampled)
            if (lengths != null) {
                // in other units the same ways are the shortest, though the sums of these lengths are rounded
                val tenths = case.graph.centrality(DoubleArray(lengths.size) { lengths[it] * 0.1 })
                assertClose(result.betweenness, tenths.betweenness, "betweenness by tenths")
                assertClose(result.linkBetweenness, tenths.linkBetweenness, "betweenness of the links by tenths")
            }
        }
    }

    /** The same to the last digit on any number of threads, at once and step by step, and while it goes on. */
    @Test
    fun centralityOnThreads() {
        val random = Random(17)
        // several blocks of nodes; some links are missing, and most nodes of the last one have none
        for ((n, m) in listOf(900 to 4_000, 3_000 to 500)) for (directed in listOf(false, true)) {
            val graph = graphOfNumbers(n, IntArray(m) { if (it % 50 == 0) -1 else random.nextInt(n) }, IntArray(m) { if (it % 50 == 0) -1 else random.nextInt(n) }, directed)
            // with lengths from some of the nodes, without from all
            for ((lengths, samples) in listOf(null to null, DoubleArray(m) { random.nextInt(1, 20) / 7.0 } to 800)) {
                fun same(expected: Centrality, found: Centrality, what: String) {
                    assertContentEquals(expected.betweenness, found.betweenness, what)
                    assertContentEquals(expected.linkBetweenness, found.linkBetweenness, what)
                    assertContentEquals(expected.closeness, found.closeness, what)
                    assertEquals(listOf(expected.diameter, expected.meanPathLength, expected.isSampled), listOf(found.diameter, found.meanPathLength, found.isSampled), what)
                }
                val one = graph.centralityComputationOn(1, lengths, samples).run()
                same(one, graph.centrality(lengths, samples), "as it is")
                for (threads in listOf(2, 16)) {
                    same(one, graph.centralityComputationOn(threads, lengths, samples).run(), "$threads threads")
                    val computation = graph.centralityComputationOn(threads, lengths, samples)
                    val slow = graph.centralityComputationOn(1, lengths, samples)
                    var percent = 0
                    while (computation.step()) {
                        assertTrue(computation.progressPercent in percent..99)
                        percent = computation.progressPercent
                        // what is known so far
                        val found = computation.result()
                        while (slow.taken < computation.taken) slow.step()
                        same(slow.result(), found, "$threads threads, after ${computation.taken}")
                    }
                    same(one, computation.result(), "$threads threads, step by step")
                }
            }
        }
    }

    /** From some of the nodes: where all are alike, as from all of them; else the mean of the ways from these, for all. */
    @Test
    fun samples() {
        val circle = graphOfNumbers(60, IntArray(60) { it }, IntArray(60) { (it + 1) % 60 })
        for (lengths in listOf(null, DoubleArray(60) { 2.0 })) {
            val exact = circle.centrality(lengths)
            val sampled = circle.centrality(lengths, samples = 7)
            assertTrue(sampled.isSampled)
            for (measure in listOf<(Centrality) -> DoubleArray>({ it.betweenness }, { it.linkBetweenness }, { it.closeness })) assertEquals(measure(exact).average(), measure(sampled).average(), 1e-12)
        }
        // the shares of each node taken are those of a graph where only it leads on
        val club = graphOfNumbers(34, KARATE_FROM, KARATE_TO, directed = false)
        val closeness = DoubleArray(34)
        for (source in List(10) { it * 34 / 10 }) for ((node, d) in club.distances(source).withIndex()) if (node != source) closeness[node] += 1 / d / 33 * 3.4
        assertClose(closeness, club.centrality(samples = 10).closeness, "closeness from 10 nodes")
    }

    /** A time that grows with what is reached, not with the square of the nodes. */
    @Test
    fun centralityOfManyParts() {
        val n = 300_000
        val pairs = graphOfNumbers(n, IntArray(n / 2) { 2 * it }, IntArray(n / 2) { 2 * it + 1 })
        val result = pairs.centrality(DoubleArray(n / 2) { 0.5 })
        assertEquals(1, result.diameter)
        assertEquals(1 / (n * (n - 1.0)), result.linkBetweenness[7], 1e-20)
        assertEquals(result.linkBetweenness[7], pairs.centrality().linkBetweenness[7])
    }

    /** A chain with several links from each node to the next: more shortest ways than a Double can count. */
    @Test
    fun manyShortestWays() {
        for ((nodes, times) in listOf(1_100 to 2, 700 to 10)) {
            val from = IntArray((nodes - 1) * times) { it / times }
            val several = graphOfNumbers(nodes, from, IntArray(from.size) { from[it] + 1 })
            val single = graphOfNumbers(nodes, IntArray(nodes - 1) { it }, IntArray(nodes - 1) { it + 1 }).centrality()
            for (lengths in listOf(null, DoubleArray(from.size) { 1.0 })) {
                val result = several.centrality(lengths)
                assertClose(single.betweenness, result.betweenness, "betweenness", 1e-12)
                assertClose(DoubleArray(from.size) { single.linkBetweenness[it / times] / times }, result.linkBetweenness, "betweenness of the links", 1e-12)
            }
        }
        // ways of 2^512 times different numbers to one node: 600 pairs of links in a row, and a single link past them
        val pairs = IntArray(1_200) { it / 2 }
        val graph = graphOfNumbers(601, pairs + 0, IntArray(1_200) { pairs[it] + 1 } + 600)
        val lengths = DoubleArray(1_201) { if (it == 1_200) 600.0 else 1.0 }
        assertTrue(graph.centrality(lengths).let { it.betweenness.all { b -> b >= 0.0 && b <= 1.0 } && it.linkBetweenness[1_200] < 1e-100 })
    }

    /** A length too small to change a distance: no node is passed twice. */
    @Test
    fun tinyLengths() {
        val line = graphOfNumbers(4, intArrayOf(0, 1, 2), intArrayOf(1, 2, 3), directed = false)
        val expected = line.centrality()
        val result = line.centrality(doubleArrayOf(1.0, 1e-17, 1.0))
        assertClose(expected.betweenness, result.betweenness, "betweenness", 1e-12)
        assertClose(expected.linkBetweenness, result.linkBetweenness, "betweenness of the links", 1e-12)
    }

    /** Of the same length but for the rounding, and no more: neither beside a large length nor beside one without a way through. */
    @Test
    fun sameLengths() {
        val most = Double.MAX_VALUE
        val triangle = graphOfNumbers(3, intArrayOf(0, 0, 1), intArrayOf(1, 2, 2))
        for (lengths in listOf(doubleArrayOf(most, most, most), doubleArrayOf(1.0, most, Double.POSITIVE_INFINITY))) {
            val result = triangle.centrality(lengths)
            assertContentEquals(doubleArrayOf(0.0, 0.0, 0.0), result.betweenness)
            assertEquals(1 / 6.0, result.linkBetweenness[1], 1e-12)
        }
        val behind = graphOfNumbers(4, intArrayOf(0, 1, 2, 1), intArrayOf(1, 2, 3, 3))
        for (large in listOf(1e9, 1e12, 1e15)) {
            val result = behind.centrality(doubleArrayOf(large, 1.0, 1.0, 1.0))
            assertClose(doubleArrayOf(0.0, 2 / 6.0, 0.0, 0.0), result.betweenness, "betweenness behind $large", 1e-12)
        }
        // a long way of small lengths beside a link as long: half of the ways each
        val n = 100_000
        val long = graphOfNumbers(n + 1, IntArray(n + 1) { if (it < n) it else 0 }, IntArray(n + 1) { if (it < n) it + 1 else n })
        val result = long.centralityComputation(DoubleArray(n + 1) { if (it < n) 0.1 else n * 0.1 }, samples = 1).run()
        assertEquals(0.5 / n, result.linkBetweenness[n], 1e-12)
    }

    /** The weights of the links of one node do not matter for another, however far apart they are. */
    @Test
    fun pageRankOfWeightsFarApart() {
        for (directed in listOf(true, false)) {
            val from = intArrayOf(0, 1, 2)
            val to = if (directed) intArrayOf(1, 2, 0) else intArrayOf(3, 4, 5)
            val graph = graphOfNumbers(7, from, to, directed)
            val expected = graph.pageRank().ranks
            for (weights in listOf(doubleArrayOf(Double.MAX_VALUE, 0.01, 1.0), doubleArrayOf(1e200, 1e-120, 1.0), doubleArrayOf(1e300, 1e-30, 1e-320))) {
                val result = graph.pageRank(weights)
                assertTrue(result.isConverged)
                assertClose(expected, result.ranks, "PageRank", 1e-12)
            }
        }
        val nearlyOne = graphOfNumbers(3, intArrayOf(0, 0), intArrayOf(1, 2), directed = false).pageRank(damping = 0.99999999)
        assertEquals(false, nearlyOne.isConverged)
    }

    /** What depends on the proportions of the weights is the same whatever their unit, as far as a Double goes. */
    @Test
    fun hugeAndTinyWeights() = cases(60, seed = 11) { case, _ ->
        val ranks = case.graph.pageRank(case.weights).ranks
        val communities = case.graph.louvain(case.weights)
        for (exponent in listOf(-1000, -600, 600, 1000)) {
            val weights = DoubleArray(case.weights.size) { case.weights[it] * 2.0.pow(exponent) }
            assertClose(ranks, case.graph.pageRank(weights).ranks, "PageRank of weights times 2^$exponent", 1e-12)
            val same = case.graph.louvain(weights)
            assertContentEquals(communities.groups, same.groups)
            assertEquals(communities.modularity, same.modularity, 1e-12)
            assertEquals(communities.modularity, case.graph.modularity(communities.groups, weights), 1e-12)
            assertContentEquals(case.graph.communities(case.weights).groups, case.graph.communities(weights).groups)
        }
    }

    /** Weights that grow along a chain: each round of the Louvain method moves nearly every node by one place. */
    @Test
    fun communitiesOfGrowingWeights() {
        val n = 50_000
        val chain = graphOfNumbers(n, IntArray(n - 1) { it }, IntArray(n - 1) { it + 1 })
        assertTrue(chain.louvain(DoubleArray(n - 1) { it + 1.0 }).modularity > 0.98)
        assertTrue(chain.communities(DoubleArray(n - 1) { it + 1.0 }).modularity > 0.98)
        // few links between many nodes: only the nodes that have some are visited
        val few = graphOfNumbers(1_000_000, IntArray(3_999) { it }, IntArray(3_999) { it + 1 })
        val alone = graphOfNumbers(4_000, IntArray(3_999) { it }, IntArray(3_999) { it + 1 })
        val weights = DoubleArray(3_999) { it + 1.0 }
        assertContentEquals(alone.louvain(weights).groups, few.louvain(weights).groups.copyOf(4_000))
        assertContentEquals(alone.communities(weights).groups, few.communities(weights).groups.copyOf(4_000))
    }

    @Test
    fun partsOfTheGraph() = cases(400, seed = 7) { case, _ ->
        val n = case.n
        val d = case.distances { 1.0 }
        val together = { a: Int, b: Int -> d[a][b] != Double.POSITIVE_INFINITY && d[b][a] != Double.POSITIVE_INFINITY }
        val first = IntArray(n) { a -> (0..a).first { together(a, it) } }
        val numbers = first.distinct()
        assertContentEquals(IntArray(n) { numbers.indexOf(first[it]) }, case.graph.strongComponents())

        val neighbors = List(n) { a -> (0 until n).filter { it != a && case.linked(a, it) }.toSet() }
        assertContentEquals(IntArray(n) { neighbors[it].size }, case.graph.neighborCounts())
        val triangles = LongArray(n) { a -> neighbors[a].sumOf { b -> neighbors[a].count { it > b && it in neighbors[b] }.toLong() } }
        assertContentEquals(triangles, case.graph.triangles())
        val pairs = LongArray(n) { neighbors[it].size * (neighbors[it].size - 1L) / 2 }
        val clustering = DoubleArray(n) { if (pairs[it] == 0L) 0.0 else triangles[it].toDouble() / pairs[it] }
        assertClose(clustering, case.graph.clustering(), "clustering")

        // the nodes left after taking those of fewer than k neighbors away
        val cores = IntArray(n)
        for (k in 1..n) {
            val left = (0 until n).toMutableSet()
            while (left.removeAll(left.filter { a -> neighbors[a].count { it in left } < k }.toSet())) { /* again */ }
            for (a in left) cores[a] = k
        }
        assertContentEquals(cores, case.graph.cores())

        val summary = case.graph.summary()
        val linked = case.steps.map { it.first to it.second }.toSet()
        assertEquals(if (n < 2) 0.0 else linked.size / (n * (n - 1.0)), summary.density, 1e-12)
        if (case.directed && linked.isNotEmpty()) assertEquals(linked.count { (a, b) -> (b to a) in linked } / linked.size.toDouble(), summary.reciprocity, 1e-12) else assertTrue(summary.reciprocity.isNaN())
        assertEquals(if (n == 0) 0.0 else clustering.average(), summary.clustering, 1e-12)
        assertEquals(if (pairs.sum() == 0L) 0.0 else triangles.sum().toDouble() / pairs.sum(), summary.transitivity, 1e-12)
        assertEquals(case.from.count { it >= 0 }, summary.linkCount)
        assertEquals(case.graph.componentCount, summary.componentCount)
    }

    @Test
    fun pageRank() = cases(150, seed = 8) { case, random ->
        val n = case.n
        for (weights in listOf(null, case.weights)) for (starts in listOf(null, if (n == 0) null else intArrayOf(random.nextInt(n), random.nextInt(n)))) {
            val weight = { link: Int -> weights?.get(link) ?: 1.0 }
            val jumps = DoubleArray(n) { if (starts == null) 1.0 / n else if (it in starts) 1.0 / starts.distinct().size else 0.0 }
            val leaving = DoubleArray(n) { a -> case.steps.filter { it.first == a }.sumOf { weight(it.third) } }
            var ranks = jumps
            repeat(250) {
                val next = DoubleArray(n)
                val lost = (0 until n).filter { leaving[it] == 0.0 }.sumOf { ranks[it] }
                for ((a, b, link) in case.steps) if (leaving[a] > 0) next[b] += 0.85 * ranks[a] * weight(link) / leaving[a]
                for (a in 0 until n) next[a] += (0.15 + 0.85 * lost) * jumps[a]
                ranks = next
            }
            val result = case.graph.pageRank(weights, starts = starts)
            assertClose(ranks, result.ranks, "PageRank", 1e-8)
            assertTrue(result.isConverged)
            if (n > 0) assertEquals(1.0, result.ranks.sum(), 1e-12)
        }
    }

    /** In a large graph too the ranks are those that they converge to: the limit does not grow with the number of nodes. */
    @Test
    fun pageRankOfManyNodes() {
        val n = 300_000
        val random = Random(3)
        val graph = graphOfNumbers(n, IntArray(2 * n) { random.nextInt(n) }, IntArray(2 * n) { (random.nextInt(n).toLong() * random.nextInt(n) / n).toInt() })
        val result = graph.pageRank()
        val exact = graph.pageRank(tolerance = 1e-14)
        assertTrue(result.isConverged && result.iterations > 10, "${result.iterations} iterations")
        assertTrue(result.ranks.indices.sumOf { abs(result.ranks[it] - exact.ranks[it]) } < 1e-8)
        // a strong damping takes as long as it needs: a circle, from one node, against the exact ranks
        val length = 2_000
        val circle = graphOfNumbers(length, IntArray(length) { it }, IntArray(length) { (it + 1) % length })
        for (damping in listOf(0.0, 0.5, 0.999)) {
            val ranks = circle.pageRank(damping = damping, starts = intArrayOf(0))
            assertTrue(ranks.isConverged, "damping $damping")
            var expected = (1 - damping) / (1 - (1..length).fold(1.0) { x, _ -> x * damping })
            var error = 0.0
            for (node in 0 until length) { error += abs(ranks.ranks[node] - expected); expected *= damping }
            assertTrue(error < 1e-5, "damping $damping: $error")
        }
        val stopped = graph.pageRank(maximumIterations = 2)
        assertEquals(false, stopped.isConverged)
        assertEquals(2, stopped.iterations)
    }

    @Test
    fun orderAndLongestWay() = cases(300, seed = 9) { case, random ->
        val n = case.n
        // the links from the smaller number to the larger: no circle
        val from = IntArray(case.from.size) { minOf(case.from[it], case.to[it]) }
        val to = IntArray(case.from.size) { maxOf(case.from[it], case.to[it]) }
        val graph = graphOfNumbers(n, from, to)
        val order = graph.topologicalOrder()
        assertEquals((0 until n).toList(), order.sorted())
        for (link in from.indices) if (from[link] != to[link]) assertTrue(order.indexOf(from[link]) < order.indexOf(to[link]))
        val lengths = DoubleArray(from.size) { random.nextInt(0, 5).toDouble() }
        val durations = DoubleArray(n) { random.nextInt(0, 5).toDouble() }
        for ((d, l) in listOf(null to null, durations to null, null to lengths, durations to lengths)) {
            val ends = DoubleArray(n)
            for (node in 0 until n) {
                ends[node] = (d?.get(node) ?: 0.0) + (from.indices.filter { to[it] == node && from[it] >= 0 && from[it] != node }.maxOfOrNull { ends[from[it]] + (l?.get(it) ?: if (d == null) 1.0 else 0.0) } ?: 0.0)
            }
            assertContentEquals(ends, graph.longestWay(d, l).ends)
            val path = graph.criticalPath(d, l)
            if (n == 0) { assertNull(path); continue }
            assertNotNull(path)
            assertEquals(ends.max(), path.length)
            for (i in path.links.indices) assertTrue(from[path.links[i]] == path.nodes[i] && to[path.links[i]] == path.nodes[i + 1])
            assertEquals(path.length, path.nodes.sumOf { d?.get(it) ?: 0.0 } + path.links.sumOf { l?.get(it) ?: if (d == null) 1.0 else 0.0 })
        }
    }

    @Test
    fun communities() = cases(200, seed = 10) { case, random ->
        val n = case.n
        val groups = IntArray(n) { random.nextInt(4) - 9 }
        for (weights in listOf(null, case.weights)) {
            val between = Array(n) { DoubleArray(n) }
            for ((a, b, link) in case.steps) {
                val weight = weights?.get(link) ?: 1.0
                between[a][b] += weight
                if (case.directed) between[b][a] += weight
            }
            val total = between.sumOf { it.sum() }
            fun modularity(of: IntArray): Double = if (total == 0.0) 0.0 else (0 until n).sumOf { a -> (0 until n).sumOf { b -> if (of[a] != of[b]) 0.0 else between[a][b] / total - between[a].sum() * between[b].sum() / total / total } }
            assertEquals(modularity(groups), case.graph.modularity(groups, weights), 1e-9)
            val found = case.graph.louvain(weights)
            assertEquals(modularity(found.groups), found.modularity, 1e-9)
            // numbered by their first node
            assertEquals((0 until found.count).toList(), found.groups.distinct())
            // no better alone, nor all together
            assertTrue(found.modularity >= modularity(IntArray(n) { it }) - 1e-9 && found.modularity >= -1e-9)
            assertContentEquals(found.groups, case.graph.louvain(weights).groups)
            // tiny weights give the same communities as the usual ones: a power of 2, so that no digit changes
            if (weights != null) assertContentEquals(found.groups, case.graph.louvain(DoubleArray(weights.size) { weights[it] * 2.0.pow(-60) }).groups)
        }
    }

    /** The Leiden method: what its communities promise, and how near they come to the best ones there are. */
    @Test
    fun communitiesInOnePiece() {
        // how much less than the best on average
        var missing = 0.0
        var divided = 0
        cases(300, seed = 12) { case, _ ->
            val n = case.n
            for (weights in listOf(null, case.weights)) for (resolution in listOf(1.0, 0.4, 2.5)) {
                val between = Array(n) { DoubleArray(n) }
                for ((a, b, link) in case.steps) {
                    val weight = weights?.get(link) ?: 1.0
                    between[a][b] += weight
                    if (case.directed) between[b][a] += weight
                }
                val strengths = DoubleArray(n) { between[it].sum() }
                val total = strengths.sum()
                fun modularity(of: IntArray): Double = if (total == 0.0) 0.0 else (0 until n).sumOf { a -> (0 until n).sumOf { b -> if (of[a] != of[b]) 0.0 else between[a][b] / total - resolution * strengths[a] * strengths[b] / total / total } }
                val communities = case.graph.communities(weights, resolution)
                val groups = communities.groups
                assertEquals(modularity(groups), communities.modularity, 1e-9)
                assertEquals(communities.modularity, case.graph.modularity(groups, weights, resolution), 1e-12)
                assertEquals((0 until communities.count).toList(), groups.distinct())
                assertContentEquals(groups, case.graph.communities(weights, resolution).groups)
                if (weights != null) assertContentEquals(groups, case.graph.communities(DoubleArray(weights.size) { weights[it] * 2.0.pow(-60) }, resolution).groups)
                for (group in 0 until communities.count) {
                    val members = (0 until n).filter { groups[it] == group }
                    val reached = mutableSetOf(members[0])
                    while (reached.addAll(members.filter { a -> reached.any { between[a][it] > 0.0 } })) { /* again */ }
                    assertEquals(members.toSet(), reached, "a community in one piece")
                    // no two better together
                    for (other in 0 until group) assertTrue(modularity(IntArray(n) { if (groups[it] == other) group else groups[it] }) <= communities.modularity + 1e-5, "two communities better together")
                }
                // no node better elsewhere, nor alone
                for (node in 0 until n) for (group in 0..communities.count) {
                    assertTrue(modularity(groups.copyOf().also { it[node] = group }) <= communities.modularity + 1e-5, "node $node better in $group")
                }
                if (n <= 6) {
                    // every way to divide the nodes: each in a group of those before, or in a new one
                    var most = Double.NEGATIVE_INFINITY
                    val of = IntArray(n)
                    fun divide(node: Int, count: Int) {
                        if (node == n) most = maxOf(most, modularity(of))
                        else for (group in 0..count) { of[node] = group; divide(node + 1, maxOf(count, group + 1)) }
                    }
                    divide(0, 0)
                    assertTrue(communities.modularity <= most + 1e-9)
                    missing += most - communities.modularity
                    divided++
                }
            }
        }
        assertTrue(divided > 100 && missing / divided < 0.0002, "$missing missing in $divided")
    }

    /** Large enough for communities to come apart, and the same on every platform. */
    @Test
    fun communitiesOfLargerGraphs() {
        val random = Random(7)
        fun links(n: Int, m: Int): Pair<IntArray, IntArray> = IntArray(m) { random.nextInt(n) } to IntArray(m) { random.nextInt(n) }
        val (from, to) = links(10_000, 30_000)
        val communities = graphOfNumbers(10_000, from, to).communities()
        val inside = from.indices.filter { communities.groups[from[it]] == communities.groups[to[it]] }
        val pieces = graphOfNumbers(10_000, IntArray(inside.size) { from[inside[it]] }, IntArray(inside.size) { to[inside[it]] }).componentCount
        assertEquals(pieces, communities.count)
        // without the refinement 0.40
        assertTrue(communities.modularity > 0.42, "modularity ${communities.modularity}")

        val pinned = Random(7)
        val a = IntArray(900) { pinned.nextInt(300) }
        val b = IntArray(900) { pinned.nextInt(300) }
        assertEquals(-1402469678, graphOfNumbers(300, a, b).communities().groups.contentHashCode())
        // many nodes without a link in between change nothing
        val spread = graphOfNumbers(300_000, IntArray(900) { a[it] * 1000 }, IntArray(900) { b[it] * 1000 }).communities()
        assertEquals(-1402469678, IntArray(300) { spread.groups[it * 1000] }.let { groups -> groups.distinct().let { all -> IntArray(300) { all.indexOf(groups[it]) } } }.contentHashCode())
        assertEquals(300_000, spread.groups.size)
    }

    /** Two cliques, and a link so heavy that they do not show in the modularity. */
    @Test
    fun communitiesBesideAHeavyLink() {
        val from = ArrayList<Int>()
        val to = ArrayList<Int>()
        fun link(a: Int, b: Int) { from.add(a); to.add(b) }
        link(0, 1)
        for (start in listOf(2, 7)) for (a in 0 until 5) for (b in 0 until a) link(start + a, start + b)
        val graph = graphOfNumbers(12, from.toIntArray(), to.toIntArray())
        for (heavy in listOf(1e6, 1e20, 1e30)) for (resolution in listOf(2.5, 3.0)) {
            val weights = DoubleArray(from.size) { if (it == 0) heavy else 1.0 }
            // at these resolutions the two nodes of the heavy link are best apart
            assertContentEquals(intArrayOf(0, 1, 2, 2, 2, 2, 2, 3, 3, 3, 3, 3), graph.communities(weights, resolution).groups, "$heavy at $resolution")
        }
    }

    private fun Double.pow(exponent: Int): Double = (1..abs(exponent)).fold(1.0) { x, _ -> if (exponent < 0) x / this else x * this }

    /** Zachary's karate club, against NetworkX 3.7: betweenness_centrality, harmonic_centrality / 33, average_clustering… */
    @Test
    fun karateClub() {
        val graph = graphOfNumbers(34, KARATE_FROM, KARATE_TO, directed = false)
        val centrality = graph.centrality()
        assertEquals(0.43763528138528146, centrality.betweenness[0], 1e-12)
        assertEquals(0.14365680615680618, centrality.betweenness[2], 1e-12)
        assertEquals(0.7020202020202019, centrality.closeness[0], 1e-12)
        assertEquals(0.025252525252525245, centrality.linkBetweenness[0], 1e-12)
        assertEquals(5, centrality.diameter)
        assertEquals(2.408199643493761, centrality.meanPathLength, 1e-12)
        val summary = graph.summary()
        assertEquals(0.5706384782076823, summary.clustering, 1e-12)
        assertEquals(0.2556818181818182, summary.transitivity, 1e-12)
        assertEquals(0.13903743315508021, summary.density, 1e-12)
        assertEquals(-0.47561309768461413, summary.assortativity, 1e-12)
        assertTrue(summary.reciprocity.isNaN())
        assertEquals(0.09699728637778932, graph.pageRank().ranks[0], 1e-5)
        assertEquals(4, graph.cores().max())
        assertEquals(45L, graph.triangles().sum() / 3)
        val communities = graph.louvain()
        assertEquals(4, communities.count)
        assertTrue(communities.modularity in 0.415..0.4198, "modularity ${communities.modularity}")
        // the best there is
        assertEquals(0.4197896, graph.communities().modularity, 1e-7)
        assertEquals(4, graph.communities().count)
        assertTrue(graph.communities(resolution = 3.0).count > 4 && graph.communities(resolution = 0.3).count < 4)
        // from some of the nodes only, one step after the other
        val computation = graph.centralityComputationOn(1, samples = 10)
        var steps = 1
        while (computation.step()) steps++
        assertEquals(10, steps)
        assertEquals(100, computation.progressPercent)
        assertTrue(computation.isDone && computation.result().isSampled)
        assertContentEquals(graph.centrality(samples = 10).betweenness, computation.result().betweenness)
        assertContentEquals(centrality.betweenness, graph.centrality(samples = 99).betweenness)
    }

    /** Neither recursion nor a time that grows with the square: a long chain, a star and a circle. */
    @Test
    fun largeSimpleGraphs() {
        val n = 200_000
        val chain = graphOfNumbers(n, IntArray(n - 1) { it }, IntArray(n - 1) { it + 1 })
        assertEquals(n - 1.0, chain.distances(0)[n - 1])
        assertEquals(n, chain.shortestPath(0, n - 1, DoubleArray(n - 1) { 0.5 })!!.nodes.size)
        assertEquals(n, chain.strongComponents().max() + 1)
        assertEquals(n - 1.0, chain.criticalPath()!!.length)
        assertEquals(1, chain.cores().max())
        val star = graphOfNumbers(n, IntArray(n - 1), IntArray(n - 1) { it + 1 }, directed = false)
        assertEquals(0L, star.triangles().sum())
        assertEquals(1, star.louvain().count)
        assertEquals(1, star.communities().count)
        assertTrue(chain.communities().modularity > 0.99)
        assertEquals(2, star.hops(5).max())
        val circle = graphOfNumbers(n, IntArray(n) { it }, IntArray(n) { (it + 1) % n })
        assertEquals(0, circle.strongComponents().max())
        assertEquals(n, assertFailsWith<IntegrityException> { circle.topologicalOrder() }.keys.size)
    }

    @Test
    fun whatIsRefused() {
        val graph = graphOfNumbers(3, intArrayOf(0, 1, -1), intArrayOf(1, 2, -1))
        for (bad in listOf(-1.0, Double.NaN)) {
            assertTrue("row 1" in assertFailsWith<IllegalArgumentException> { graph.distances(0, doubleArrayOf(1.0, bad, 1.0)) }.message!!)
            assertFailsWith<IllegalArgumentException> { graph.pageRank(doubleArrayOf(1.0, bad, 1.0)) }
            assertFailsWith<IllegalArgumentException> { graph.louvain(doubleArrayOf(1.0, bad, 1.0)) }
            assertFailsWith<IllegalArgumentException> { graph.communities(doubleArrayOf(1.0, bad, 1.0)) }
            graph.communities(doubleArrayOf(1.0, 1.0, bad))
            assertFailsWith<IllegalArgumentException> { graph.criticalPath(durations = doubleArrayOf(1.0, bad, 1.0)) }
            // the row that is no link is not looked at
            graph.distances(0, doubleArrayOf(1.0, 1.0, bad))
            graph.louvain(doubleArrayOf(1.0, 1.0, bad))
        }
        assertEquals(1.0, graph.distances(0, doubleArrayOf(0.0, 1.0, 1.0))[2])
        assertTrue("is 0" in assertFailsWith<IllegalArgumentException> { graph.centrality(doubleArrayOf(0.0, 1.0, 1.0)) }.message!!)
        assertFailsWith<IllegalArgumentException> { graph.distances(3) }
        assertFailsWith<IllegalArgumentException> { graph.hops(-1) }
        assertFailsWith<IllegalArgumentException> { graph.distances(0, doubleArrayOf(1.0)) }
        assertFailsWith<IllegalArgumentException> { graph.pageRank(damping = 1.0) }
        assertFailsWith<IllegalArgumentException> { graph.pageRank(starts = intArrayOf()) }
        assertFailsWith<IllegalArgumentException> { graph.centrality(samples = 0) }
        assertFailsWith<IllegalArgumentException> { graph.modularity(intArrayOf(1)) }
        for (bad in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) assertFailsWith<IllegalArgumentException> { graph.communities(resolution = bad) }
        for (bad in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) assertFailsWith<IllegalArgumentException> { graph.modularity(IntArray(3), resolution = bad) }
        assertFailsWith<IllegalArgumentException> { graph.criticalPath(lengths = doubleArrayOf(1.0, Double.POSITIVE_INFINITY, 1.0)) }
        val undirected = graphOfNumbers(3, intArrayOf(0, 1), intArrayOf(1, 2), directed = false)
        assertFailsWith<IllegalArgumentException> { undirected.topologicalOrder() }
        assertFailsWith<IllegalArgumentException> { graphOfNumbers(3, intArrayOf(0), intArrayOf(3)) }
        assertFailsWith<IllegalArgumentException> { graphOfNumbers(3, intArrayOf(-1), intArrayOf(0)) }
    }

    /** What a graph gives is the caller's: changing it changes nothing in the graph. */
    @Test
    fun resultsAreCopies() {
        val graph = graphOfNumbers(3, intArrayOf(0, 1, 2), intArrayOf(1, 2, 0))
        graph.triangles().fill(9)
        graph.strongComponents().fill(9)
        graph.communities().groups.fill(9)
        assertContentEquals(intArrayOf(0, 0, 0), graph.communities().groups)
        graph.centrality().betweenness.fill(9.0)
        assertContentEquals(longArrayOf(1, 1, 1), graph.triangles())
        assertContentEquals(intArrayOf(0, 0, 0), graph.strongComponents())
        assertTrue(graph.centrality().betweenness.all { it <= 1.0 })
        val line = graphOfNumbers(2, intArrayOf(0), intArrayOf(1))
        line.topologicalOrder().fill(9)
        assertContentEquals(intArrayOf(0, 1), line.topologicalOrder())
    }

    private companion object {
        val KARATE_FROM = intArrayOf(
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 2, 2,
            2, 2, 3, 3, 3, 4, 4, 5, 5, 5, 6, 8, 8, 8, 9, 13, 14, 14, 15, 15, 18, 18, 19, 20, 20, 22, 22, 23, 23, 23,
            23, 23, 24, 24, 24, 25, 26, 26, 27, 28, 28, 29, 29, 30, 30, 31, 31, 32,
        )
        val KARATE_TO = intArrayOf(
            1, 2, 3, 4, 5, 6, 7, 8, 10, 11, 12, 13, 17, 19, 21, 31, 2, 3, 7, 13, 17, 19, 21, 30, 3, 7, 8, 9, 13, 27,
            28, 32, 7, 12, 13, 6, 10, 6, 10, 16, 16, 30, 32, 33, 33, 33, 32, 33, 32, 33, 32, 33, 33, 32, 33, 32, 33, 25, 27, 29,
            32, 33, 25, 27, 31, 31, 29, 33, 33, 31, 33, 32, 33, 32, 33, 32, 33, 33,
        )
    }
}
