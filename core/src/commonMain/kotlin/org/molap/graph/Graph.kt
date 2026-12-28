/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graph

import org.molap.dataframe.DataFrame
import org.molap.dataframe.IntColumn
import org.molap.dataframe.InternalMolapApi
import org.molap.dataframe.parallelProcessors
import org.molap.platform.sharedLazy
import kotlin.concurrent.Volatile

/**
 * Marks the networks and the graphs of MOLAP (`org.molap.network`, `org.molap.graph`), whose names and conventions may
 * still change in a release of 2027.
 *
 * @author Luc Girardin
 */
@RequiresOptIn("The networks and the graphs of MOLAP are new: they may still change.", RequiresOptIn.Level.WARNING)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
annotation class ExperimentalGraphApi

/**
 * Which links of a node are meant, in a directed graph. In a graph without directions every link is meant, whichever is
 * asked for.
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
enum class Direction {
    /** The links that start from the node. */
    OUT,

    /** The links that end at the node. */
    IN,

    /** Both. */
    BOTH,
}

/**
 * Who is linked to whom: the structure of a network, without its data. The nodes are numbered from 0 until [nodeCount],
 * and a link is the position of its row in the table of links, from 0 until [linkRows]: `links.readValues(column)[link]` is its
 * value in a column. It is not the key of the row, which a filter keeps.
 *
 * A graph is a view of its table: nothing is computed until it is asked for, and it follows the table. The links of
 * each node are kept once looked up, and so are the results that take long: see [centrality] and [communities].
 * After a change of the ends of the links the next question computes again what it needs. A change of another column costs
 * nothing if the table tells which one: most views do not (renamed or filtered, with columns added), so that any change of
 * them computes again. Each function answers from one state of the table; several of them together do through a [snapshot].
 * A table that changes on another thread is read within its lock if it has one ([org.molap.dataframe.Lockable]), the snapshot
 * taken there then being free to use without: `table.locked { graph.snapshot() }`.
 *
 * A row without one of its two ends is no link. A link from a node to itself is one, but the measures ([degrees],
 * [strengths], [neighbors] and all the others) leave it out. Several links between the same two nodes count as many times,
 * except where the neighbors of a node are counted: [neighbors], [cores], [triangles], [clustering] and [summary].
 *
 * A weight says how strong a link is, a length how far apart it puts its nodes: they are given as an array, a number for each
 * row of the table of links. In a graph without directions every link leads both ways.
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
class Graph internal constructor(
    /** Whether the links have a direction. */
    val isDirected: Boolean,
    private val source: EndsSource,
) {
    @Volatile
    private var latest: Structure? = null

    /** The structure of the links as they are now: the one kept, unless the ends of the links have changed. */
    internal fun structure(): Structure {
        val ends = source.ends()
        latest?.let { if (it.ends === ends) return it }
        return Structure(ends).also { latest = it }
    }

    /** The number of nodes. */
    val nodeCount: Int get() = source.ends().nodeCount

    /** The number of rows of the table of links, those without one of their ends included. */
    val linkRows: Int get() = source.ends().from.size

    /** The number of links. */
    val linkCount: Int get() = structure().linkCount

    /** The key of the [node]. */
    fun keyOf(node: Int): Any? = source.ends().keys[node]

    /**
     * The number of the node of this [key], -1 if there is none. A number is the same key whatever its class (2 as an Int, a
     * Long or a Double), but for a Double beyond 2^53, which no longer holds every whole number.
     */
    fun nodeOf(key: Any?): Int = source.ends().numbers.get(key)

    /** The node that the [link] starts from, -1 if the row is no link. */
    fun from(link: Int): Int = source.ends().from[link]

    /** The node that the [link] goes to, -1 if the row is no link. */
    fun to(link: Int): Int = source.ends().to[link]

    /**
     * Calls [action] with each link of the [node] and the node at its other end: those that start from it first, then those
     * that end at it, in the order of the table. A link from the node to itself comes once.
     */
    fun forEachLink(node: Int, direction: Direction = Direction.BOTH, action: (link: Int, other: Int) -> Unit) {
        structure().forEachLink(node, effective(direction), action)
    }

    /** The nodes linked to the [node], each once, without itself, by their numbers. */
    fun neighbors(node: Int, direction: Direction = Direction.BOTH): IntArray {
        val found = LinkedHashSet<Int>()
        structure().forEachLink(node, effective(direction)) { _, other -> if (other != node) found.add(other) }
        return found.toIntArray().also { it.sort() }
    }

    /** The number of nodes linked to each node, whatever the direction: each once, and without itself. */
    fun neighborCounts(): IntArray = structure().neighbors.let { neighbors -> IntArray(neighbors.nodeCount) { neighbors.count(it) } }

    /** The number of links of each node. */
    fun degrees(direction: Direction = Direction.BOTH): IntArray = structure().degrees(effective(direction)).copyOf()

    /**
     * The sum of the [weights] of the links of each node: a weight for each row of the table of links, not negative.
     */
    fun strengths(weights: DoubleArray, direction: Direction = Direction.BOTH): DoubleArray =
        structure().strengths(weights, effective(direction))

    /**
     * The connected part each node belongs to, the links followed in both directions: numbers from 0, in the order of the
     * first node of each part. A node without links is a part of its own.
     */
    fun components(): IntArray = structure().components.copyOf()

    /** The number of connected parts. */
    val componentCount: Int get() = structure().componentCount

    /**
     * The part each node belongs to in which every node leads to every other along the directions of the links: numbers from 0,
     * in the order of the first node of each part. Without directions the same as [components].
     */
    fun strongComponents(): IntArray = structure().let { if (isDirected) it.strongComponents.copyOf() else it.components.copyOf() }

    /**
     * How many links away each node is from the nearest of the [starts], 0 for these and -1 if no way leads to it or only one
     * of more than [limit] links.
     */
    fun hops(vararg starts: Int, limit: Int = Int.MAX_VALUE, direction: Direction = Direction.OUT): IntArray {
        require(limit >= 0) { "A number of links from 0, not $limit" }
        val structure = structure().also { it.requireNodes(starts) }
        val ways = structure.ways(effective(direction))
        val hops = IntArray(structure.ends.nodeCount) { -1 }
        var ends = IntArray(maxOf(starts.size, 16))
        var count = 0
        for (node in starts) if (hops[node] < 0) {
            hops[node] = 0
            ends[count++] = node
        }
        var head = 0
        while (head < count) {
            val node = ends[head++]
            if (hops[node] >= limit) break
            for (i in ways.starts[node] until ways.starts[node + 1]) {
                val other = ways.others[i]
                if (hops[other] >= 0) continue
                hops[other] = hops[node] + 1
                if (count == ends.size) ends = ends.copyOf(minOf(count.toLong() * 2, hops.size.toLong()).toInt())
                ends[count++] = other
            }
        }
        return hops
    }

    /**
     * The length of the shortest way from the node [start] to each node, infinite if there is none: the [lengths] of its links
     * added up, or their number if not given. A length is a number from 0; no way goes through a link of an infinite one. With
     * the [direction] [Direction.IN] the links are followed backwards, which gives the ways to [start].
     */
    fun distances(start: Int, lengths: DoubleArray? = null, direction: Direction = Direction.OUT): DoubleArray {
        val structure = structure().also { it.requireNodes(intArrayOf(start)) }
        if (lengths != null) requireLengths(lengths, structure.ends.from)
        return ShortestWays(structure.ways(effective(direction)), lengths, intArrayOf(start)).distances
    }

    /**
     * The shortest way from the node [start] to the node [end], by the [lengths] of the links or their number (see
     * [distances]): null if there is none, and always the same one if there are several.
     */
    fun shortestPath(start: Int, end: Int, lengths: DoubleArray? = null, direction: Direction = Direction.OUT): Path? {
        val structure = structure().also { it.requireNodes(intArrayOf(start, end)) }
        if (lengths != null) requireLengths(lengths, structure.ends.from)
        return ShortestWays(structure.ways(effective(direction)), lengths, intArrayOf(start), end).pathTo(end)
    }

    /**
     * What the shortest paths between all the nodes tell: which nodes and links lie on many of them (betweenness), and how
     * near the others are to a node (closeness). By the [lengths] of the links, more than 0, or their number; along their
     * directions. Of several shortest paths between two nodes each counts for its part: those of the same length, but for the
     * rounding of its last digits.
     *
     * This takes a time that grows with the number of nodes times that of links: for 10,000 nodes and 100,000 links about a second
     * on 18 processors, 11 on one and some 20 in the browser, three to four times as long with [lengths], and some 200 times as long for
     * ten times as many of both. All processors take part on the JVM and native, and the result is the same to the last digit on one.
     * With [samples] the paths are taken from as many nodes only, at equal distances in their order, and the result is an
     * estimate. [centralityComputation] does the same step by step.
     */
    fun centrality(lengths: DoubleArray? = null, samples: Int? = null): Centrality = structure().centrality(isDirected, lengths, samples).copy()

    /** The computation of the [centrality], to be run step by step. It does not follow the table. */
    fun centralityComputation(lengths: DoubleArray? = null, samples: Int? = null): CentralityComputation =
        structure().centralityComputation(isDirected, lengths?.copyOf(), samples)

    /**
     * The PageRank of each node: the share of its time that a walker spends there who follows the links, each as often as
     * its share of the [weights] of those that leave the node (all alike if not given), and who starts anew somewhere with the
     * probability 1 - [damping], and always from a node that no link leaves.
     *
     * The walker starts anew at any node, or with [starts] at one of these: the ranks then say how near the nodes are to them
     * (a personalised PageRank).
     *
     * It is computed anew until the ranks change by less than the [tolerance] in all, whatever the number of nodes: about 130 times
     * at most with the damping of 0.85, 2,000 with 0.99. It ends before that after [maximumIterations], 250,000 if not given, which
     * only a damping above 0.9999 can need: [PageRank.isConverged] tells.
     */
    fun pageRank(weights: DoubleArray? = null, damping: Double = 0.85, starts: IntArray? = null, tolerance: Double = 1e-9, maximumIterations: Int? = null): PageRank {
        val structure = structure()
        if (starts != null) structure.requireNodes(starts)
        if (weights != null) requireWeights(weights, structure.ends.from)
        val strengths = if (weights != null) structure.strengths(weights, effective(Direction.OUT))
        else structure.degrees(effective(Direction.OUT)).let { degrees -> DoubleArray(degrees.size) { degrees[it].toDouble() } }
        return pageRankOf(structure.ways(effective(Direction.IN)), weights, strengths, damping, starts, tolerance, maximumIterations)
    }

    /**
     * The core number of each node: the largest k such that the node is in a part of the graph where each has k neighbors at
     * least. The directions are ignored.
     */
    fun cores(): IntArray = coresOf(structure().neighbors)

    /** The number of triangles of nodes linked with each other that each node is a corner of. The directions are ignored. */
    fun triangles(): LongArray = structure().triangles.copyOf()

    /**
     * The clustering of each node: the share of the pairs of its neighbors that are linked with each other, 0 with fewer than
     * two neighbors. The directions are ignored.
     */
    fun clustering(): DoubleArray = structure().clustering()

    /** The graph in a few numbers: its density, reciprocity, assortativity, clustering and transitivity. */
    fun summary(): GraphSummary = summaryOf(structure(), isDirected)

    /**
     * The communities of the graph: groups of nodes that are linked more among themselves than with the others, by the [weights]
     * of the links, or their number if not given. They are those of a large [modularity], found by the Leiden method; each is in one
     * piece. More of a [resolution] than 1 gives more and smaller ones, less than 1 fewer and larger ones. The directions are ignored,
     * and the same graph always has the same communities.
     */
    fun communities(weights: DoubleArray? = null, resolution: Double = 1.0): Communities = structure().communities(weights, resolution).copy()

    /**
     * The communities of the graph by the older and simpler Louvain method: see [communities], which finds better ones as a rule. One of
     * these can be in several pieces. The same graph always has the same.
     */
    fun louvain(weights: DoubleArray? = null): Communities {
        return structure().louvain(weights).copy()
    }

    /**
     * The modularity of the nodes in these [groups], any numbers: the share of the [weights] of the links (of the links if not
     * given) that is inside the groups, less the share that would be there if they were drawn at random between nodes of the
     * same strengths. That share counts [resolution] times. The directions are ignored.
     */
    fun modularity(groups: IntArray, weights: DoubleArray? = null, resolution: Double = 1.0): Double {
        val structure = structure()
        require(resolution >= 0.0 && resolution < Double.POSITIVE_INFINITY) { "The resolution is a number from 0, not $resolution" }
        require(groups.size == structure.ends.nodeCount) { "${groups.size} groups for ${structure.ends.nodeCount} nodes" }
        if (weights != null) requireWeights(weights, structure.ends.from)
        val numbers = HashMap<Int, Int>()
        val numbered = IntArray(groups.size) { numbers.getOrPut(groups[it]) { numbers.size } }
        return modularityOf(structure.neighbors.starts, structure.neighbors.others, structure.neighbors.sums(weights?.let { inRange(it, structure.ends.from) }), numbered, resolution)
    }

    /**
     * The nodes in an order in which each comes after all those that lead to it: tasks after those they depend on.
     *
     * @throws IntegrityException if there is none, as the links go round in a circle, with the nodes on one
     */
    fun topologicalOrder(): IntArray {
        requireDirections()
        return structure().descent.order.copyOf()
    }

    /**
     * The longest way along the links, that which decides when all is done: [durations] says how long each node takes and
     * [lengths] what each link adds, numbers from 0. With neither it is the way of the most links. Null if there is no node.
     *
     * @throws IntegrityException if the links go round in a circle, with the nodes on one
     */
    fun criticalPath(durations: DoubleArray? = null, lengths: DoubleArray? = null): Path? = longestWay(durations, lengths).path

    internal fun longestWay(durations: DoubleArray?, lengths: DoubleArray?): LongestWay {
        requireDirections()
        val structure = structure()
        if (durations != null) {
            require(durations.size == structure.ends.nodeCount) { "${durations.size} durations for ${structure.ends.nodeCount} nodes" }
            for (node in durations.indices) require(durations[node] >= 0.0 && durations[node] != Double.POSITIVE_INFINITY) { "The duration of the node ${structure.ends.keys[node]} is ${durations[node]}: durations are numbers from 0" }
        }
        if (lengths != null) {
            requireLengths(lengths, structure.ends.from)
            for (link in lengths.indices) require(structure.ends.from[link] < 0 || lengths[link] != Double.POSITIVE_INFINITY) { "The length of the link in row $link is infinite" }
        }
        return LongestWay(structure.descent, durations, lengths)
    }

    private fun requireDirections() = require(isDirected) { "Without directions no node comes before another" }

    /** As [centrality], the result kept for the next who asks for the same: not to be changed. */
    internal fun keptCentrality(lengths: DoubleArray?, samples: Int?): Centrality = structure().centrality(isDirected, lengths, samples)

    /** As [communities], the result kept: not to be changed. */
    internal fun keptCommunities(weights: DoubleArray?, resolution: Double): Communities = structure().communities(weights, resolution)

    /** As [louvain], the result kept: not to be changed. */
    internal fun keptLouvain(weights: DoubleArray?): Communities = structure().louvain(weights)

    /** As [centralityComputation], on so many [threads], for the tests. */
    internal fun centralityComputationOn(threads: Int, lengths: DoubleArray? = null, samples: Int? = null): CentralityComputation =
        structure().centralityComputation(isDirected, lengths, samples, threads)

    /** How many times the results that are kept for the next were computed, for the tests. */
    internal val computations: Int get() = structure().recent.computed

    /** The graph as it is now, which no longer follows the table. What was computed already is kept. */
    fun snapshot(): Graph {
        val now = structure()
        return Graph(isDirected, FixedEnds(now.ends)).also { it.latest = now }
    }

    private fun effective(direction: Direction): Direction = if (isDirected) direction else Direction.BOTH

    override fun toString(): String = "Graph(${if (isDirected) "directed" else "undirected"})"

    /** Who is above whom, the links going down: refused if there is a cycle. */
    internal fun descent(): Descent = structure().descent

    /** Whether the links of each node have been looked up for the state of now, for the tests. */
    internal val isIndexed: Boolean get() = latest.let { it != null && it.isIndexed }
}

/**
 * The graph of the links in the rows of the data frame, the nodes at their ends given by the columns [from] and [to]: the
 * nodes are those that occur, numbered in the order in which they first do, in [from] and then in [to].
 */
@ExperimentalGraphApi
fun <C> DataFrame<*, C, *>.graph(from: C, to: C, directed: Boolean = true): Graph =
    Graph(directed, TableEnds(this, from, to, null, null))

/**
 * The graph of [nodeCount] nodes and of the links between them that are given by number: the one at the place i of the arrays leads
 * from the node [from]`[i]` to [to]`[i]`, or is none if both are -1. The key of a node is its number. The arrays are not copied, and
 * must not be changed.
 */
@InternalMolapApi
@ExperimentalGraphApi
fun graphOfNumbers(nodeCount: Int, from: IntArray, to: IntArray, directed: Boolean = true): Graph {
    require(from.size == to.size) { "${from.size} starts and ${to.size} ends of links" }
    for (link in from.indices) {
        require((from[link] in 0 until nodeCount && to[link] in 0 until nodeCount) || (from[link] == -1 && to[link] == -1)) { "The link $link from ${from[link]} to ${to[link]}, with $nodeCount nodes" }
    }
    val keys = IntColumn(IntArray(nodeCount) { it })
    return Graph(directed, FixedEnds(Ends(from, to, keys) { NodeNumbers().also { for (node in 0 until nodeCount) it.getOrPut(node, node) } }))
}

/**
 * What is computed of one state of the [ends] of the links: each part when first asked for, then kept.
 *
 * @author Luc Girardin
 */
@OptIn(ExperimentalGraphApi::class)
internal class Structure(val ends: Ends) {
    private val outgoing = sharedLazy { Adjacency.of(ends.nodeCount, ends.from, ends.to) }
    private val incoming = sharedLazy { Adjacency.of(ends.nodeCount, ends.to, ends.from) }
    private val outDegrees by sharedLazy { counts(ends.from, ends.to) }
    private val inDegrees by sharedLazy { counts(ends.to, ends.from) }
    private val allDegrees by sharedLazy { IntArray(ends.nodeCount) { outDegrees[it] + inDegrees[it] } }

    /** The links of each node in both directions, in the order of the table: those from it and those to it together. */
    private val both by sharedLazy { Adjacency.both(ends.nodeCount, ends.from, ends.to) }

    val isIndexed: Boolean get() = outgoing.isInitialized() || incoming.isInitialized()

    val neighbors: Neighbors by sharedLazy { Neighbors.of(ends.nodeCount, outgoing.value, incoming.value) }

    val triangles: LongArray by sharedLazy { trianglesOf(neighbors) }

    val strongComponents: IntArray by sharedLazy { strongPartsOf(outgoing.value) }

    /** The links by which each node is left, in this direction. */
    fun ways(direction: Direction): Adjacency = when (direction) {
        Direction.OUT -> outgoing.value
        Direction.IN -> incoming.value
        Direction.BOTH -> both
    }

    fun clustering(): DoubleArray {
        val triangles = triangles
        return DoubleArray(triangles.size) { node ->
            val pairs = neighbors.count(node).toLong() * (neighbors.count(node) - 1)
            if (pairs == 0L) 0.0 else 2.0 * triangles[node] / pairs
        }
    }

    fun requireNodes(nodes: IntArray) {
        for (node in nodes) require(node in 0 until ends.nodeCount) { "No node $node: there are ${ends.nodeCount}" }
    }

    fun centralityComputation(directed: Boolean, lengths: DoubleArray?, samples: Int?, threads: Int = parallelProcessors): CentralityComputation {
        if (lengths != null) requireLengths(lengths, ends.from, positive = true)
        val out = if (directed) Direction.OUT else Direction.BOTH
        val into = if (directed) Direction.IN else Direction.BOTH
        return CentralityComputation(ends.nodeCount, ends.from.size, ways(out), ways(into), lengths, samples, threads)
    }

    /** What takes longest, asked for by several columns and again after an edit of another one. */
    val recent = Recent()

    fun centrality(directed: Boolean, lengths: DoubleArray?, samples: Int?): Centrality =
        recent.get(Triple("centrality", directed, samples), lengths) { centralityComputation(directed, it, samples).run() }

    fun communities(weights: DoubleArray?, resolution: Double): Communities {
        if (weights != null) requireWeights(weights, ends.from)
        return recent.get("communities" to resolution, weights) { own -> leidenOf(neighbors, own?.let { inRange(it, ends.from) }, resolution) }
    }

    fun louvain(weights: DoubleArray?): Communities {
        if (weights != null) requireWeights(weights, ends.from)
        return recent.get("louvain", weights) { own -> louvainOf(neighbors, own?.let { inRange(it, ends.from) }) }
    }

    val descent: Descent by sharedLazy { Descent(ends, outgoing.value, incoming) }

    val linkCount: Int by sharedLazy { ends.from.count { it >= 0 } }

    val components: IntArray by sharedLazy { connectedParts() }

    val componentCount: Int by sharedLazy { (components.maxOrNull() ?: -1) + 1 }

    fun degrees(direction: Direction): IntArray = when (direction) {
        Direction.OUT -> outDegrees
        Direction.IN -> inDegrees
        Direction.BOTH -> allDegrees
    }

    inline fun forEachLink(node: Int, direction: Direction, action: (link: Int, other: Int) -> Unit) {
        require(node in 0 until ends.nodeCount) { "No node $node: there are ${ends.nodeCount}" }
        if (direction != Direction.IN) {
            val out = outgoing.value
            for (i in out.starts[node] until out.starts[node + 1]) action(out.links[i], out.others[i])
        }
        if (direction != Direction.OUT) {
            val into = incoming.value
            for (i in into.starts[node] until into.starts[node + 1]) {
                // a link from the node to itself: already among those that start from it
                if (direction == Direction.IN || into.others[i] != node) action(into.links[i], into.others[i])
            }
        }
    }

    fun strengths(weights: DoubleArray, direction: Direction): DoubleArray {
        val from = ends.from
        val to = ends.to
        require(weights.size == from.size) { "${weights.size} weights for ${from.size} rows of links" }
        val sums = DoubleArray(ends.nodeCount)
        // one after the other, in the order of the table: the same digits whatever the number of processors
        for (link in from.indices) {
            val a = from[link]
            val b = to[link]
            if (a < 0) continue
            val weight = requireWeight(weights[link], link)
            if (a == b) continue
            if (direction != Direction.IN) sums[a] += weight
            if (direction != Direction.OUT) sums[b] += weight
        }
        return sums
    }

    /** How many links have each node in [ends], leaving out those with the same node in [others]. */
    private fun counts(ends: IntArray, others: IntArray): IntArray {
        val counts = IntArray(this.ends.nodeCount)
        for (link in ends.indices) if (ends[link] >= 0 && ends[link] != others[link]) counts[ends[link]]++
        return counts
    }

    /** By joining the two ends of each link (union-find): neither recursion nor the links of each node. */
    private fun connectedParts(): IntArray {
        val parent = IntArray(ends.nodeCount) { it }
        fun root(node: Int): Int {
            var n = node
            while (parent[n] != n) {
                parent[n] = parent[parent[n]]
                n = parent[n]
            }
            return n
        }
        for (link in ends.from.indices) {
            if (ends.from[link] < 0) continue
            val a = root(ends.from[link])
            val b = root(ends.to[link])
            // the smallest number stands for the part
            if (a < b) parent[b] = a else if (b < a) parent[a] = b
        }
        val numbers = IntArray(parent.size)
        var count = 0
        // the root of a part comes before its other nodes
        for (node in parent.indices) {
            val r = root(node)
            numbers[node] = if (r == node) count++ else numbers[r]
        }
        return numbers
    }
}

/**
 * The [MOST] results last computed of a graph and of numbers of its links, the same numbers held once.
 *
 * @author Luc Girardin
 */
internal class Recent {
    private class Kept(val what: Any, val numbers: DoubleArray?, val result: Any)

    @Volatile
    private var kept: List<Kept> = emptyList()

    /** How many were computed, for the tests. */
    @Volatile
    var computed = 0
        private set

    /** The result of [compute] for a copy of the [numbers]: the one kept if [what] and the numbers are the same. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> get(what: Any, numbers: DoubleArray?, compute: (DoubleArray?) -> T): T {
        kept.firstOrNull { it.what == what && it.numbers.contentEquals(numbers) }?.let { return it.result as T }
        val own = numbers?.let { n -> kept.firstOrNull { it.numbers.contentEquals(n) }?.numbers ?: n.copyOf() }
        val result = compute(own)
        computed++
        kept = (listOf(Kept(what, own, result)) + kept).take(MOST)
        return result
    }

    private companion object {
        const val MOST = 16
    }
}

internal fun requireWeights(weights: DoubleArray, from: IntArray) {
    require(weights.size == from.size) { "${weights.size} weights for ${from.size} rows of links" }
    for (link in from.indices) if (from[link] >= 0) requireWeight(weights[link], link)
}

/**
 * The [weights] of the links, multiplied by a power of 2 if they are so large or so small that their sums or products would leave
 * the range of a Double: for what depends on their proportions only. No digit changes, but of those that are so much smaller than the
 * largest that they do not matter beside it.
 */
internal fun inRange(weights: DoubleArray, from: IntArray): DoubleArray {
    var largest = 0.0
    for (link in from.indices) if (from[link] >= 0 && weights[link] > largest) largest = weights[link]
    if (largest == 0.0 || (largest > 1e-120 && largest < 1e120)) return weights
    val factor = toOne(largest)
    return DoubleArray(weights.size) { weights[it] * factor }
}

/** The power of 2 that brings the [weight], more than 0, near to 1. */
internal fun toOne(weight: Double): Double {
    var factor = 1.0
    while (weight * factor >= 2.0) factor /= 2
    while (weight * factor < 1.0 && factor < 1e300) factor *= 2
    return factor
}

internal fun requireWeight(weight: Double, link: Int, what: String = "weight"): Double {
    require(weight >= 0.0 && weight != Double.POSITIVE_INFINITY) { "The $what of the link in row $link is $weight, not a number from 0" }
    return weight
}

/**
 * The links of each node in one direction: those of a node from starts[node] until starts[node + 1], the [links] and the
 * nodes at their other end ([others]), in the order of the table.
 *
 * @author Luc Girardin
 */
internal class Adjacency private constructor(val starts: IntArray, val links: IntArray, val others: IntArray) {
    companion object {
        /** The links of each node whichever of their ends it is, those from a node to itself left out. */
        fun both(nodeCount: Int, from: IntArray, to: IntArray): Adjacency {
            val starts = IntArray(nodeCount + 1)
            var count = 0L
            for (link in from.indices) if (from[link] >= 0 && from[link] != to[link]) {
                starts[from[link] + 1]++
                starts[to[link] + 1]++
                count += 2
            }
            require(count <= Int.MAX_VALUE) { "${count / 2} links, more than ${Int.MAX_VALUE / 2} that can be followed both ways" }
            for (node in 0 until nodeCount) starts[node + 1] += starts[node]
            val next = starts.copyOf(nodeCount)
            val links = IntArray(starts[nodeCount])
            val others = IntArray(links.size)
            for (link in from.indices) {
                val a = from[link]
                val b = to[link]
                if (a < 0 || a == b) continue
                val atA = next[a]++
                links[atA] = link
                others[atA] = b
                val atB = next[b]++
                links[atB] = link
                others[atB] = a
            }
            return Adjacency(starts, links, others)
        }

        fun of(nodeCount: Int, ends: IntArray, others: IntArray): Adjacency {
            val starts = IntArray(nodeCount + 1)
            for (node in ends) if (node >= 0) starts[node + 1]++
            for (node in 0 until nodeCount) starts[node + 1] += starts[node]
            val next = starts.copyOf(nodeCount)
            val links = IntArray(starts[nodeCount])
            val there = IntArray(links.size)
            for (link in ends.indices) {
                val node = ends[link]
                if (node < 0) continue
                val at = next[node]++
                links[at] = link
                there[at] = others[link]
            }
            return Adjacency(starts, links, there)
        }
    }
}
