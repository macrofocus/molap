/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graph

/**
 * A graph in a few numbers: see [Graph.summary].
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
class GraphSummary internal constructor(
    val nodeCount: Int,
    /** The number of links, those of the same two nodes and those from a node to itself included. */
    val linkCount: Int,
    /** The number of connected parts, the links followed in both directions. */
    val componentCount: Int,
    /** The share of the pairs of nodes that are linked, of the pairs in both directions if the graph is directed; 0 with fewer than two nodes. */
    val density: Double,
    /** The share of the linked pairs that are linked the other way too, NaN if the graph has no directions or no links. */
    val reciprocity: Double,
    /**
     * The correlation between the numbers of neighbors of the two nodes of each pair that is linked: above 0 if those with
     * many are linked with each other, below 0 if with those that have few, NaN if all have as many.
     */
    val assortativity: Double,
    /** The mean of [Graph.clustering]. */
    val clustering: Double,
    /** The share of the ways over two links that a third one closes to a triangle. */
    val transitivity: Double,
) {
    override fun toString(): String =
        "GraphSummary($nodeCount nodes, $linkCount links, $componentCount components, density $density, reciprocity $reciprocity, " +
            "assortativity $assortativity, clustering $clustering, transitivity $transitivity)"
}

@OptIn(ExperimentalGraphApi::class)
internal fun summaryOf(structure: Structure, directed: Boolean): GraphSummary {
    val neighbors = structure.neighbors
    val n = neighbors.nodeCount
    // in one direction, or in both as one
    var linked = 0L
    var mutual = 0L
    for (direction in neighbors.directions) {
        if (direction.toInt() and Neighbors.TO_IT.toInt() == 0) continue
        linked++
        if (direction.toInt() and Neighbors.FROM_IT.toInt() != 0) mutual++
    }
    val possible = n.toDouble() * (n - 1)
    val density = if (n < 2) 0.0 else if (directed) linked / possible else neighbors.others.size / possible
    var count = 0.0
    var sum = 0.0
    var squares = 0.0
    var products = 0.0
    var clustered = 0.0
    var closed = 0L
    var open = 0L
    for (node in 0 until n) {
        val degree = neighbors.count(node).toDouble()
        for (i in neighbors.starts[node] until neighbors.starts[node + 1]) {
            count++
            sum += degree
            squares += degree * degree
            products += degree * neighbors.count(neighbors.others[i])
        }
        val pairs = neighbors.count(node).toLong() * (neighbors.count(node) - 1)
        if (pairs > 0) clustered += 2.0 * structure.triangles[node] / pairs
        closed += 2 * structure.triangles[node]
        open += pairs
    }
    val mean = sum / count
    val variance = squares / count - mean * mean
    return GraphSummary(
        n, structure.linkCount, structure.componentCount, density,
        if (directed && linked > 0) mutual.toDouble() / linked else Double.NaN,
        // of numbers of neighbors: a variance this small is rounding
        if (count == 0.0 || variance <= 1e-12) Double.NaN else (products / count - mean * mean) / variance,
        if (n > 0) clustered / n else 0.0,
        if (open > 0) closed.toDouble() / open else 0.0,
    )
}

/** The number of triangles that each node is a corner of. */
internal fun trianglesOf(neighbors: Neighbors): LongArray {
    val n = neighbors.nodeCount
    // each link from the node of fewer neighbors to that of more: no node has many left, also those that had
    val starts = IntArray(n + 1)
    fun goesUp(node: Int, other: Int): Boolean {
        val a = neighbors.count(node)
        val b = neighbors.count(other)
        return a < b || (a == b && node < other)
    }
    for (node in 0 until n) {
        var up = 0
        for (i in neighbors.starts[node] until neighbors.starts[node + 1]) if (goesUp(node, neighbors.others[i])) up++
        starts[node + 1] = starts[node] + up
    }
    val above = IntArray(starts[n])
    for (node in 0 until n) {
        var at = starts[node]
        for (i in neighbors.starts[node] until neighbors.starts[node + 1]) if (goesUp(node, neighbors.others[i])) above[at++] = neighbors.others[i]
    }
    // the parts have counts and marks of their own, 12 bytes a node: 240 MB of them at most
    val parts = overNodes(starts, maximumParts = (20_000_000L / maxOf(n, 1)).coerceIn(1L, 64L).toInt()) { a, b -> trianglesFrom(a, b, starts, above) }
    val counts = parts[0]
    for (part in 1 until parts.size) for (node in counts.indices) counts[node] += parts[part][node]
    return counts
}

private fun trianglesFrom(a: Int, b: Int, starts: IntArray, above: IntArray): LongArray {
    val counts = LongArray(starts.size - 1)
    val marked = IntArray(counts.size) { -1 }
    for (node in a until b) {
        for (i in starts[node] until starts[node + 1]) marked[above[i]] = node
        for (i in starts[node] until starts[node + 1]) {
            val second = above[i]
            var found = 0
            for (k in starts[second] until starts[second + 1]) {
                val third = above[k]
                if (marked[third] == node) {
                    counts[third]++
                    found++
                }
            }
            counts[second] += found.toLong()
            counts[node] += found.toLong()
        }
    }
    return counts
}

/** The core numbers of the nodes, by taking those of the fewest neighbors away first (Batagelj and Zaveršnik, 2003). */
internal fun coresOf(neighbors: Neighbors): IntArray {
    val n = neighbors.nodeCount
    val degrees = IntArray(n) { neighbors.count(it) }
    val most = degrees.maxOrNull() ?: 0
    // the nodes sorted by their number of neighbors left: where each number begins
    val begins = IntArray(most + 2)
    for (degree in degrees) begins[degree + 1]++
    for (degree in 1..most + 1) begins[degree] += begins[degree - 1]
    val positions = IntArray(n)
    val sorted = IntArray(n)
    val next = begins.copyOf()
    for (node in 0 until n) {
        positions[node] = next[degrees[node]]++
        sorted[positions[node]] = node
    }
    for (i in 0 until n) {
        val node = sorted[i]
        for (k in neighbors.starts[node] until neighbors.starts[node + 1]) {
            val other = neighbors.others[k]
            val degree = degrees[other]
            if (degree <= degrees[node]) continue
            // to the place where its number begins, which then begins one further
            val first = begins[degree]++
            val there = sorted[first]
            val position = positions[other]
            sorted[first] = other
            positions[other] = first
            sorted[position] = there
            positions[there] = position
            degrees[other] = degree - 1
        }
    }
    return degrees
}

/** The parts in which each node leads to every other, numbered by their first node (Tarjan, 1972, without recursion). */
internal fun strongPartsOf(outgoing: Adjacency): IntArray {
    val n = outgoing.starts.size - 1
    val found = IntArray(n) { -1 }
    val lowest = IntArray(n)
    // the first node of its part, once it is complete
    val parts = IntArray(n) { -1 }
    val open = IntArray(n)
    var openCount = 0
    val way = IntArray(n)
    val at = IntArray(n)
    var count = 0
    for (root in 0 until n) {
        if (found[root] >= 0) continue
        var depth = 0
        way[depth] = root
        while (depth >= 0) {
            val node = way[depth]
            if (found[node] < 0) {
                found[node] = count
                lowest[node] = count++
                at[node] = outgoing.starts[node]
                open[openCount++] = node
            }
            var deeper = false
            while (at[node] < outgoing.starts[node + 1]) {
                val other = outgoing.others[at[node]++]
                if (found[other] < 0) {
                    way[++depth] = other
                    deeper = true
                    break
                }
                if (parts[other] < 0 && found[other] < lowest[node]) lowest[node] = found[other]
            }
            if (deeper) continue
            if (lowest[node] == found[node]) {
                do parts[open[--openCount]] = node while (open[openCount] != node)
            }
            depth--
            if (depth >= 0 && lowest[node] < lowest[way[depth]]) lowest[way[depth]] = lowest[node]
        }
    }
    return renumbered(parts)
}

/** The [groups] of the nodes, each less than their number, numbered from 0 in the order of their first node. */
internal fun renumbered(groups: IntArray): IntArray {
    val numbers = IntArray(groups.size) { -1 }
    var count = 0
    return IntArray(groups.size) { node ->
        if (numbers[groups[node]] < 0) numbers[groups[node]] = count++
        numbers[groups[node]]
    }
}
