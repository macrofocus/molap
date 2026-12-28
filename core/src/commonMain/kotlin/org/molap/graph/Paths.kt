/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graph

/**
 * A way through a graph: its [nodes] from the first to the last, the [links] between them, one fewer, and its [length].
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
class Path internal constructor(val nodes: IntArray, val links: IntArray, val length: Double) {
    override fun toString(): String = "Path(${nodes.joinToString(" → ")}, length $length)"
}

/** Checks the [lengths] of the links [from] some node: numbers from 0, or infinite where no way goes through the link. */
internal fun requireLengths(lengths: DoubleArray, from: IntArray, positive: Boolean = false) {
    require(lengths.size == from.size) { "${lengths.size} lengths for ${from.size} rows of links" }
    for (link in from.indices) {
        if (from[link] < 0) continue
        val length = lengths[link]
        require(length >= 0.0) { "The length of the link in row $link is $length: lengths are numbers from 0" }
        require(!positive || length > 0.0) { "The length of the link in row $link is 0: with such links the shortest paths cannot be counted" }
    }
}

/**
 * The search for the shortest ways from some nodes along the [ways], by the [lengths] of the links or, without them, by
 * their number. Of ways of the same length the first found is kept: always the same.
 *
 * @author Luc Girardin
 */
@OptIn(ExperimentalGraphApi::class)
internal class ShortestWays(private val ways: Adjacency, private val lengths: DoubleArray?, starts: IntArray, target: Int = -1) {
    /** The length of the way to each node, infinite if there is none. */
    val distances = DoubleArray(ways.starts.size - 1) { Double.POSITIVE_INFINITY }

    /** The link by which each node is reached, and the node before it: -1 for the starts and what is not reached. Only for a way to a target. */
    private val lastLink = IntArray(if (target < 0) 0 else distances.size) { -1 }
    private val before = IntArray(lastLink.size) { -1 }

    init {
        if (lengths == null) byNumber(starts, target) else byLength(lengths, starts, target)
    }

    private fun byNumber(starts: IntArray, target: Int) {
        val queue = IntArray(distances.size)
        var tail = 0
        for (node in starts) if (distances[node] != 0.0) {
            distances[node] = 0.0
            queue[tail++] = node
        }
        var head = 0
        while (head < tail) {
            val node = queue[head++]
            if (node == target) return
            for (i in ways.starts[node] until ways.starts[node + 1]) {
                val other = ways.others[i]
                if (distances[other] != Double.POSITIVE_INFINITY) continue
                distances[other] = distances[node] + 1
                if (target >= 0) {
                    lastLink[other] = ways.links[i]
                    before[other] = node
                }
                queue[tail++] = other
            }
        }
    }

    private fun byLength(lengths: DoubleArray, starts: IntArray, target: Int) {
        val heap = NodeHeap(starts.size)
        for (node in starts) if (distances[node] != 0.0) {
            distances[node] = 0.0
            heap.push(node, 0.0)
        }
        while (!heap.isEmpty) {
            val distance = heap.topKey
            val node = heap.pop()
            if (distance > distances[node]) continue
            if (node == target) return
            for (i in ways.starts[node] until ways.starts[node + 1]) {
                val other = ways.others[i]
                val there = distance + lengths[ways.links[i]]
                if (there < distances[other]) {
                    distances[other] = there
                    if (target >= 0) {
                        lastLink[other] = ways.links[i]
                        before[other] = node
                    }
                    heap.push(other, there)
                }
            }
        }
    }

    /** The way to the target [to], null if there is none. */
    fun pathTo(to: Int): Path? {
        if (distances[to] == Double.POSITIVE_INFINITY) return null
        return wayTo(to, before, lastLink, distances[to])
    }
}

/** The way to the node [to], from the link by which each node is reached and the node [before] it, -1 for the first. */
@OptIn(ExperimentalGraphApi::class)
private fun wayTo(to: Int, before: IntArray, lastLink: IntArray, length: Double): Path {
    var count = 0
    var node = to
    while (before[node] >= 0) {
        count++
        node = before[node]
    }
    val nodes = IntArray(count + 1)
    val links = IntArray(count)
    node = to
    for (i in count downTo 0) {
        nodes[i] = node
        if (i > 0) links[i - 1] = lastLink[node]
        node = before[node]
    }
    return Path(nodes, links, length)
}

/**
 * The longest way through the nodes in the [order] of the [descent], each taking its [durations] and each link its [lengths];
 * without both, the number of its links. The ends of all the nodes, and the way to the last.
 *
 * @author Luc Girardin
 */
@OptIn(ExperimentalGraphApi::class)
internal class LongestWay(descent: Descent, durations: DoubleArray?, lengths: DoubleArray?) {
    /** When each node ends: its own duration after the latest of those before it, with the length of the link from there. */
    val ends = DoubleArray(descent.order.size)

    /** The longest way, null if there is no node. */
    val path: Path?

    init {
        val lastLink = IntArray(ends.size) { -1 }
        val before = IntArray(ends.size) { -1 }
        val every = if (durations == null) 1.0 else 0.0
        for (node in descent.order) {
            var start = 0.0
            descent.forEachAbove(node) { row, above ->
                val there = ends[above] + if (lengths != null) lengths[row] else every
                // the first of equal ones, but one before the node rather than none
                if (there > start || before[node] < 0) {
                    start = there
                    lastLink[node] = row
                    before[node] = above
                }
            }
            ends[node] = start + (durations?.get(node) ?: 0.0)
        }
        var last = -1
        // of those that end last, the one that comes after the others: a last one that takes no time belongs to the way
        for (node in descent.order) if (last < 0 || ends[node] >= ends[last]) last = node
        path = if (last < 0) null else {
            wayTo(last, before, lastLink, ends[last])
        }
    }
}

/**
 * A binary heap of the nodes by a key, the smallest first; a node can be there several times.
 *
 * @author Luc Girardin
 */
internal class NodeHeap(capacity: Int) {
    private var nodes = IntArray(maxOf(capacity, 16))
    private var keys = DoubleArray(nodes.size)
    private var size = 0

    val isEmpty: Boolean get() = size == 0

    /** The key of the node that [pop] returns. */
    val topKey: Double get() = keys[0]

    fun push(node: Int, key: Double) {
        if (size == nodes.size) {
            nodes = nodes.copyOf(size * 2)
            keys = keys.copyOf(size * 2)
        }
        var i = size++
        while (i > 0) {
            val parent = (i - 1) / 2
            if (keys[parent] <= key) break
            nodes[i] = nodes[parent]
            keys[i] = keys[parent]
            i = parent
        }
        nodes[i] = node
        keys[i] = key
    }

    fun pop(): Int {
        val result = nodes[0]
        size--
        val node = nodes[size]
        val key = keys[size]
        var i = 0
        while (true) {
            var child = 2 * i + 1
            if (child >= size) break
            if (child + 1 < size && keys[child + 1] < keys[child]) child++
            if (keys[child] >= key) break
            nodes[i] = nodes[child]
            keys[i] = keys[child]
            i = child
        }
        nodes[i] = node
        keys[i] = key
        return result
    }
}
