/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graph

/**
 * The communities by the Leiden method (Traag, Waltman and van Eck, "From Louvain to Leiden: guaranteeing well-connected
 * communities", 2019). As in the Louvain method each node goes to the community where the modularity grows most, but
 *
 * - only the nodes whose neighbors have moved are looked at again, and a node may also leave for a community of its own;
 * - the nodes of the next, smaller graph are not the communities but parts of them, in which each node was joined to others that it
 *   is well linked with ([Refinement]). What was put together too early can part again, and no community is in several pieces;
 * - it begins again from the communities found, until that has made them no better [PATIENCE] times in a row.
 *
 * The paper joins the nodes of a part at random, the better the more often. Here each goes where the modularity grows most. The
 * nodes are visited in a mixed [Order] that is always the same one: the same graph always has the same communities.
 *
 * @param resolution how much the links expected by chance count: more than 1 for smaller communities, less for larger ones
 */
@OptIn(ExperimentalGraphApi::class)
internal fun leidenOf(neighbors: Neighbors, weights: DoubleArray?, resolution: Double): Communities {
    require(resolution > 0.0 && resolution < Double.POSITIVE_INFINITY) { "The resolution is a number more than 0, not $resolution" }
    val sums = neighbors.sums(weights)
    // only the nodes with links: the others, of which there can be many more, would go through every level
    val linked = IntArray((0 until neighbors.nodeCount).count { neighbors.count(it) > 0 })
    val numbers = IntArray(neighbors.nodeCount) { -1 }
    var count = 0
    for (node in numbers.indices) if (neighbors.count(node) > 0) {
        numbers[node] = count
        linked[count++] = node
    }
    val starts = IntArray(count + 1) { if (it < count) neighbors.starts[linked[it]] else neighbors.others.size }
    val whole = Level(starts, IntArray(neighbors.others.size) { numbers[neighbors.others[it]] }, sums, DoubleArray(count))
    var groups = IntArray(count) { it }
    // the first ones found are taken whatever it says: beside a very heavy link the others do not show in it
    var modularity = Double.NEGATIVE_INFINITY
    val budget = Budget(VISITS)
    val order = Order()
    var inVain = 0
    if (whole.total > 0.0) while (inVain < PATIENCE && budget.visits > 0) {
        // the node of the level that each node of the graph is in
        val places = IntArray(groups.size) { it }
        var communities = groups.copyOf()
        var level = whole
        while (true) {
            moveNodes(level, order.of(level.linked), communities, resolution, budget)
            communities = renumbered(communities)
            // each node a community of its own: nothing left to join
            if ((communities.maxOrNull() ?: -1) + 1 == level.count) break
            val parts = renumbered(Refinement(level, order.of(level.linked), communities, resolution).parts)
            val next = level.joined(parts)
            if (next.count == level.count) break
            val ofParts = IntArray(next.count)
            for (node in parts.indices) ofParts[parts[node]] = communities[node]
            for (node in places.indices) places[node] = parts[places[node]]
            communities = ofParts
            level = next
        }
        val found = renumbered(IntArray(places.size) { communities[places[it]] })
        val better = modularityOf(starts, whole.others, sums, found, resolution)
        if (better > modularity + LEAST_IMPROVEMENT) inVain = 0 else inVain++
        if (better >= modularity) {
            groups = found
            modularity = better
        }
    }
    for (node in numbers.indices) if (numbers[node] >= 0) numbers[node] = groups[numbers[node]]
    val result = renumbered(inOnePiece(neighbors, sums, numbers))
    return Communities(result, (result.maxOrNull() ?: -1) + 1, modularityOf(neighbors.starts, neighbors.others, sums, result, resolution))
}

/**
 * How many neighbors may still be looked at, some seconds in all. A level is left as it is after a tenth of what is left, but not before
 * 20 times its nodes and links: where the weights grow along a chain, the first one would take it all, and beginning again brings more.
 */
private class Budget(var visits: Long)

private const val VISITS = 500_000_000L

/** What it takes to look at a node, in neighbors. */
private const val NODE_VISITS = 8

/** How many times in a row it begins again without finding better communities. */
private const val PATIENCE = 3

/** What the modularity has to grow by to count as better: less takes several times as long for nothing one would notice. */
private const val LEAST_IMPROVEMENT = 1e-5

/** Mixes the nodes, by a sequence of numbers that is always the same (Marsaglia, 2003): on every platform. */
private class Order {
    private var state = 88172645463325252L

    fun of(nodes: IntArray): IntArray {
        val mixed = nodes.copyOf()
        for (i in mixed.size - 1 downTo 1) {
            state = state xor (state shl 13)
            state = state xor (state ushr 7)
            state = state xor (state shl 17)
            // the upper 32 bits, as a share of i + 1
            val k = ((state ushr 32) * (i + 1) ushr 32).toInt()
            val node = mixed[i]
            mixed[i] = mixed[k]
            mixed[k] = node
        }
        return mixed
    }
}

/** A gain below this share of the strength of a node is rounding. */
private const val LEAST_GAIN = 1e-12

/**
 * Moves the nodes of the [level] between the [communities], numbers below their count, until no node has a better one: first all in the
 * [order] given, then those with a neighbor that went elsewhere.
 */
private fun moveNodes(level: Level, order: IntArray, communities: IntArray, resolution: Double, budget: Budget) {
    val count = level.count
    val ofCommunity = DoubleArray(count)
    val sizes = IntArray(count)
    for (node in 0 until count) {
        ofCommunity[communities[node]] += level.strengths[node]
        sizes[communities[node]]++
    }
    // numbers without a node: the last one is taken for a node that leaves alone
    val empty = IntArray(count)
    var emptyCount = 0
    for (community in count - 1 downTo 0) if (sizes[community] == 0) empty[emptyCount++] = community
    val toCommunity = DoubleArray(count)
    val touched = IntArray(count)
    val isTouched = BooleanArray(count)
    // the nodes to look at, in a ring
    val queue = IntArray(count)
    val isQueued = BooleanArray(count)
    var waiting = 0
    var head = 0
    for (node in order) {
        queue[waiting++] = node
        isQueued[node] = true
    }
    val limit = maxOf(budget.visits / 10, 20 * (level.others.size + NODE_VISITS.toLong() * level.linked.size))
    var visits = 0L
    while (waiting > 0 && visits < limit) {
        val node = queue[head]
        head = if (head + 1 == count) 0 else head + 1
        waiting--
        isQueued[node] = false
        val own = communities[node]
        val strength = level.strengths[node]
        val expected = strength / level.total * resolution
        var touchedCount = 0
        for (i in level.starts[node] until level.starts[node + 1]) {
            val community = communities[level.others[i]]
            if (!isTouched[community]) {
                isTouched[community] = true
                touched[touchedCount++] = community
            }
            toCommunity[community] += level.weights[i]
        }
        visits += level.starts[node + 1] - level.starts[node] + NODE_VISITS
        ofCommunity[own] -= strength
        if (--sizes[own] == 0) ofCommunity[own] = 0.0
        val least = LEAST_GAIN * strength
        var best = own
        var bestGain = toCommunity[own] - ofCommunity[own] * expected
        for (t in 0 until touchedCount) {
            val community = touched[t]
            val gain = toCommunity[community] - ofCommunity[community] * expected
            if (gain > bestGain + least) {
                bestGain = gain
                best = community
            }
        }
        // alone it gains nothing: better than a loss
        if (bestGain < -least && sizes[own] > 0) best = empty[--emptyCount]
        else if (best != own && sizes[own] == 0) empty[emptyCount++] = own
        for (t in 0 until touchedCount) {
            toCommunity[touched[t]] = 0.0
            isTouched[touched[t]] = false
        }
        ofCommunity[best] += strength
        sizes[best]++
        if (best == own) continue
        communities[node] = best
        for (i in level.starts[node] until level.starts[node + 1]) {
            val other = level.others[i]
            if (isQueued[other] || communities[other] == best) continue
            isQueued[other] = true
            val tail = head + waiting
            queue[if (tail >= count) tail - count else tail] = other
            waiting++
        }
    }
    budget.visits -= visits
}

/**
 * The [parts] of the [communities] of a [level]: at first each node is one, then each that is still alone and well linked with the rest
 * of its community joins the part of it, itself well linked with the rest, where the modularity grows most. Only nodes linked
 * with each other are joined.
 *
 * @author Luc Girardin
 */
private class Refinement(private val level: Level, order: IntArray, communities: IntArray, resolution: Double) {
    /** The part of each node, by the number of one of its nodes. */
    val parts = IntArray(level.count) { it }

    init {
        val count = level.count
        val ofCommunity = DoubleArray(count)
        for (node in 0 until count) ofCommunity[communities[node]] += level.strengths[node]
        val ofPart = level.strengths.copyOf()
        val sizes = IntArray(count) { 1 }
        // the weight of the links of each part with the rest of its community
        val linkedWith = DoubleArray(count)
        for (node in 0 until count) for (i in level.starts[node] until level.starts[node + 1]) {
            if (communities[level.others[i]] == communities[node]) linkedWith[node] += level.weights[i]
        }
        val toPart = DoubleArray(count)
        val touched = IntArray(count)
        val isTouched = BooleanArray(count)
        fun isWellLinked(part: Int, community: Int): Boolean =
            linkedWith[part] >= ofPart[part] / level.total * resolution * (ofCommunity[community] - ofPart[part])
        for (node in order) {
            val community = communities[node]
            if (sizes[node] != 1 || parts[node] != node || !isWellLinked(node, community)) continue
            val expected = level.strengths[node] / level.total * resolution
            var touchedCount = 0
            for (i in level.starts[node] until level.starts[node + 1]) {
                if (communities[level.others[i]] != community) continue
                val part = parts[level.others[i]]
                if (!isTouched[part]) {
                    isTouched[part] = true
                    touched[touchedCount++] = part
                }
                toPart[part] += level.weights[i]
            }
            var best = node
            var bestGain = LEAST_GAIN * level.strengths[node]
            for (t in 0 until touchedCount) {
                val part = touched[t]
                val gain = toPart[part] - ofPart[part] * expected
                if (gain > bestGain && isWellLinked(part, community)) {
                    bestGain = gain
                    best = part
                }
            }
            if (best != node) {
                parts[node] = best
                linkedWith[best] += linkedWith[node] - 2 * toPart[best]
                ofPart[best] += level.strengths[node]
                sizes[best]++
                sizes[node] = 0
            }
            for (t in 0 until touchedCount) {
                toPart[touched[t]] = 0.0
                isTouched[touched[t]] = false
            }
        }
    }
}

/**
 * The [groups], a node of -1 in none, those that are not in one piece taken apart, which only makes the modularity grow. The method leaves none in pieces
 * if it runs to its end; links of the weight 0 hold nothing together.
 */
private fun inOnePiece(neighbors: Neighbors, sums: DoubleArray, groups: IntArray): IntArray {
    val pieces = IntArray(groups.size) { -1 }
    val queue = IntArray(groups.size)
    for (first in groups.indices) {
        if (pieces[first] >= 0) continue
        pieces[first] = first
        var head = 0
        var tail = 0
        queue[tail++] = first
        while (head < tail) {
            val node = queue[head++]
            for (i in neighbors.starts[node] until neighbors.starts[node + 1]) {
                val other = neighbors.others[i]
                if (pieces[other] < 0 && sums[i] > 0.0 && groups[other] == groups[node]) {
                    pieces[other] = first
                    queue[tail++] = other
                }
            }
        }
    }
    return pieces
}
