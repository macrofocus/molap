/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graph

import org.molap.dataframe.Groups
import org.molap.dataframe.IntArrayList
import org.molap.platform.sharedLazy

/**
 * Who is above whom in a directed graph without cycles, the links going down: from the whole to its parts. A link from a
 * node to itself is left out, as in the measures.
 *
 * @throws IntegrityException if there is a cycle, with the nodes on one of them
 * @author Luc Girardin
 */
@OptIn(ExperimentalGraphApi::class)
internal class Descent(private val ends: Ends, private val down: Adjacency, up: Lazy<Adjacency>) {
    private val up by up

    /** The nodes, each after all those above it. */
    val order: IntArray

    /** The node right above each, -1 if none: null if a node has several links from above. */
    val parents: IntArray?

    init {
        val n = ends.nodeCount
        val waiting = IntArray(n)
        val above = IntArray(n) { -1 }
        var single = true
        for (link in ends.from.indices) {
            val a = ends.from[link]
            val b = ends.to[link]
            if (a < 0 || a == b) continue
            // the same link again is no other parent
            if (waiting[b]++ > 0 && above[b] != a) single = false
            above[b] = a
        }
        parents = if (single) above else null
        val sorted = IntArray(n)
        var count = 0
        for (node in 0 until n) if (waiting[node] == 0) sorted[count++] = node
        var next = 0
        while (next < count) {
            val node = sorted[next++]
            for (i in down.starts[node] until down.starts[node + 1]) {
                val other = down.others[i]
                if (other != node && --waiting[other] == 0) sorted[count++] = other
            }
        }
        if (count < n) throw cycle(waiting)
        order = sorted
    }

    /** How many nodes are above each, in a graph where each has one right above it at most. */
    val levels: IntArray by sharedLazy {
        val parents = checkNotNull(parents)
        val levels = IntArray(order.size)
        for (node in order) if (parents[node] >= 0) levels[node] = levels[parents[node]] + 1
        levels
    }

    /** Calls [action] with each link to the [node] from one above it, and that one. */
    inline fun forEachAbove(node: Int, action: (link: Int, above: Int) -> Unit) {
        val up = up
        for (i in up.starts[node] until up.starts[node + 1]) if (up.others[i] != node) action(up.links[i], up.others[i])
    }

    /** Calls [action] with each link of the [node] to one below it, and that one. */
    inline fun forEachBelow(node: Int, action: (link: Int, below: Int) -> Unit) {
        for (i in down.starts[node] until down.starts[node + 1]) if (down.others[i] != node) action(down.links[i], down.others[i])
    }

    /**
     * Each node with every one above it, once however many ways lead there, and with itself unless [strict]: the nodes one
     * after the other, so that those below a node come in their order.
     *
     * @throws IllegalArgumentException if there are more than [limit]
     */
    fun pairs(strict: Boolean, limit: Int): Pairs {
        val n = ends.nodeCount
        // the groups numbered as they first occur, as those of the values of a column are
        val groupOf = IntArray(n) { -1 }
        val firsts = IntArrayList()
        val parents = parents
        val rows: IntArray
        val codes: IntArray
        if (parents != null) {
            var count = if (strict) 0L else n.toLong()
            for (level in levels) count += level
            requireWithin(count <= limit, limit) { "$count" }
            rows = IntArray(count.toInt())
            codes = IntArray(rows.size)
            var at = 0
            for (node in 0 until n) {
                var above = if (strict) parents[node] else node
                while (above >= 0) {
                    if (groupOf[above] < 0) {
                        groupOf[above] = firsts.size
                        firsts.add(at)
                    }
                    rows[at] = node
                    codes[at++] = groupOf[above]
                    above = parents[above]
                }
            }
        } else {
            val allRows = IntArrayList(n)
            val allCodes = IntArrayList(n)
            val reached = IntArray(n) { -1 }
            val open = IntArrayList()
            for (node in 0 until n) {
                open.clear()
                open.add(node)
                reached[node] = node
                var next = 0
                while (next < open.size) {
                    val at = open[next++]
                    if (at != node || !strict) {
                        requireWithin(allRows.size < limit, limit) { "More" }
                        if (groupOf[at] < 0) {
                            groupOf[at] = firsts.size
                            firsts.add(allRows.size)
                        }
                        allRows.add(node)
                        allCodes.add(groupOf[at])
                    }
                    forEachAbove(at) { _, above ->
                        if (reached[above] != node) {
                            reached[above] = node
                            open.add(above)
                        }
                    }
                }
            }
            rows = allRows.toIntArray()
            codes = allCodes.toIntArray()
        }
        return Pairs(rows, Groups(firsts.size, codes, firsts.toIntArray()), groupOf)
    }

    private inline fun requireWithin(within: Boolean, limit: Int, count: () -> String) =
        require(within) { "${count()} pairs of a row and one above it, with a limit of $limit: only sum, mean, count, min, max, first and last do without them, where each row has one parent" }

    /** The cycle found by going up from the first node that still [waits][waiting] for one above it: each of these has one. */
    private fun cycle(waiting: IntArray): IntegrityException {
        val visited = IntArray(waiting.size) { -1 }
        val way = IntArrayList()
        var node = waiting.indexOfFirst { it > 0 }
        while (visited[node] < 0) {
            visited[node] = way.size
            way.add(node)
            var above = -1
            forEachAbove(node) { _, other -> if (above < 0 && waiting[other] > 0) above = other }
            node = above
        }
        // downwards, from the one with the smallest number
        val nodes = (way.size - 1 downTo visited[node]).map { way[it] }
        val first = nodes.indices.minBy { nodes[it] }
        val keys = nodes.indices.map { ends.keys[nodes[(first + it) % nodes.size]] }
        val shown = if (keys.size <= SHOWN) keys + keys[0] else keys.take(SHOWN) + "${keys.size - SHOWN} more" + keys[0]
        return IntegrityException("A cycle, that leads from a node back to itself: ${shown.joinToString(" → ")}", keys)
    }

    /**
     * Nodes ([rows]) and the group of each, those below one node: [groupOf] the group of each node, -1 if it has none.
     *
     * @author Luc Girardin
     */
    class Pairs(val rows: IntArray, val groups: Groups, val groupOf: IntArray)

    private companion object {
        /** How many keys of a cycle its message names. */
        const val SHOWN = 8
    }
}
