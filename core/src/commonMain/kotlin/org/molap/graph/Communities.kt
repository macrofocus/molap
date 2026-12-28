/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graph

/**
 * The nodes of a graph in groups that are linked more among themselves than with the others: see [Graph.communities] and [Graph.louvain].
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
class Communities internal constructor(
    /** The number of the group of each node, from 0, in the order of the first node of each. */
    val groups: IntArray,
    /** The number of groups. */
    val count: Int,
    /** How much more of the weight of the links is inside the groups than if they were drawn at random: see [Graph.modularity].
     * It is at the resolution the communities were asked for. To compare those of several ones, take [Graph.modularity] with the same for all. */
    val modularity: Double,
) {
    internal fun copy() = Communities(groups.copyOf(), count, modularity)
}

/**
 * The communities by the Louvain method (Blondel, Guillaume, Lambiotte and Lefebvre, 2008): each node in turn goes to the
 * community of a neighbor where the modularity grows most, until none moves; then the communities are the nodes of a smaller
 * graph, and so on. The nodes are visited in their order, never at random: the same graph always has the same communities.
 *
 * Until none moves can take very many rounds in a large graph, for next to nothing: a few nodes go on moving, or all of them by one
 * place in each round where the weights grow along a chain. Once [VISITS] neighbors have been looked at, a level has 20 rounds
 * therefore, and if the one before hardly joined any nodes, a single one that lets only those join that are still alone: that takes
 * half of them away at least. A graph of 10,000 nodes in a chain, or of 2 million links between 3,000 nodes, does not get there.
 */
@OptIn(ExperimentalGraphApi::class)
internal fun louvainOf(neighbors: Neighbors, weights: DoubleArray?): Communities {
    val sums = neighbors.sums(weights)
    val groups = IntArray(neighbors.nodeCount) { it }
    var level = Level(neighbors.starts, neighbors.others, sums, DoubleArray(neighbors.nodeCount))
    var visits = VISITS
    var isStuck = false
    while (true) {
        val visitsOfRound = maxOf(level.others.size, 1)
        val onlyAlone = visits <= 0 && isStuck
        if (!level.moveNodes(if (onlyAlone) 1 else (visits / visitsOfRound).coerceIn(20L, 10_000L).toInt(), onlyAlone)) break
        visits -= level.rounds.toLong() * visitsOfRound
        val numbers = renumbered(level.communities)
        for (node in groups.indices) groups[node] = numbers[groups[node]]
        val next = level.joined(numbers)
        if (next.count == level.count) break
        isStuck = next.count > level.count * 0.7
        level = next
    }
    val result = renumbered(groups)
    return Communities(result, (result.maxOrNull() ?: -1) + 1, modularityOf(neighbors.starts, neighbors.others, sums, result))
}

/** How many neighbors the Louvain method looks at before it takes care of the time: a second or two. */
private const val VISITS = 500_000_000L

/** The modularity of [groups] numbered from 0, with the [sums] of the weights between neighbors: see [Neighbors]. */
internal fun modularityOf(starts: IntArray, others: IntArray, sums: DoubleArray, groups: IntArray, resolution: Double = 1.0): Double {
    val inside = DoubleArray((groups.maxOrNull() ?: -1) + 1)
    val strengths = DoubleArray(inside.size)
    var total = 0.0
    for (node in groups.indices) {
        val group = groups[node]
        for (i in starts[node] until starts[node + 1]) {
            total += sums[i]
            strengths[group] += sums[i]
            if (groups[others[i]] == group) inside[group] += sums[i]
        }
    }
    if (total <= 0.0) return 0.0
    var modularity = 0.0
    for (group in inside.indices) modularity += inside[group] / total - resolution * (strengths[group] / total) * (strengths[group] / total)
    return modularity
}

/**
 * The graph of one level of the method, its nodes the communities of the one before, or parts of them.
 *
 * @param loops the weight inside each node
 * @author Luc Girardin
 */
internal class Level(val starts: IntArray, val others: IntArray, val weights: DoubleArray, val loops: DoubleArray) {
    val count: Int get() = loops.size
    val communities = IntArray(count) { it }
    val strengths = DoubleArray(count) { node ->
        var sum = 2 * loops[node]
        for (i in starts[node] until starts[node + 1]) sum += weights[i]
        sum
    }
    val total = strengths.sum()

    /** The nodes that can move at all: in a table of many nodes only some may have links. */
    val linked = IntArray(count).let { nodes ->
        var n = 0
        for (node in 0 until count) if (starts[node] < starts[node + 1]) nodes[n++] = node
        nodes.copyOf(n)
    }

    /** How many rounds [moveNodes] took. */
    var rounds = 0
        private set

    /**
     * Moves each node to the best community of a neighbor until none moves, in [limit] rounds at most, or only the nodes that are
     * still a community of their own ([onlyAlone]): whether one did.
     */
    fun moveNodes(limit: Int, onlyAlone: Boolean): Boolean {
        if (total <= 0.0) return false
        // a gain below this is rounding: relative to the weights where they are tiny
        val least = minOf(LEAST_GAIN, LEAST_GAIN * total)
        val ofCommunity = strengths.copyOf()
        val toCommunity = DoubleArray(count)
        val touched = IntArray(count)
        val isTouched = BooleanArray(count)
        var movedAny = false
        val sizes = if (onlyAlone) IntArray(count) { 1 } else null
        // the limit ends it too where rounding moves nodes back and forth, which very large weights can do
        do {
            var moved = false
            for (node in linked) {
                val own = communities[node]
                if (sizes != null && sizes[own] > 1) continue
                val strength = strengths[node]
                var touchedCount = 0
                for (i in starts[node] until starts[node + 1]) {
                    val community = communities[others[i]]
                    if (!isTouched[community]) {
                        isTouched[community] = true
                        touched[touchedCount++] = community
                    }
                    toCommunity[community] += weights[i]
                }
                ofCommunity[own] -= strength
                var best = own
                var bestGain = toCommunity[own] - ofCommunity[own] * strength / total
                for (t in 0 until touchedCount) {
                    val community = touched[t]
                    val gain = toCommunity[community] - ofCommunity[community] * strength / total
                    if (gain > bestGain + least) {
                        bestGain = gain
                        best = community
                    }
                }
                ofCommunity[best] += strength
                for (t in 0 until touchedCount) {
                    toCommunity[touched[t]] = 0.0
                    isTouched[touched[t]] = false
                }
                if (best != own) {
                    communities[node] = best
                    if (sizes != null) {
                        sizes[own]--
                        sizes[best]++
                    }
                    moved = true
                    movedAny = true
                }
            }
            rounds++
        } while (moved && rounds < limit)
        return movedAny
    }

    /** The graph whose nodes are the communities, by their [numbers] for the nodes of this one. */
    fun joined(numbers: IntArray): Level {
        val size = (numbers.maxOrNull() ?: -1) + 1
        val memberStarts = IntArray(size + 1)
        for (number in numbers) memberStarts[number + 1]++
        for (c in 0 until size) memberStarts[c + 1] += memberStarts[c]
        val members = IntArray(count)
        val next = memberStarts.copyOf()
        for (node in 0 until count) members[next[numbers[node]]++] = node
        val newStarts = IntArray(size + 1)
        val newOthers = IntArray(others.size)
        val newWeights = DoubleArray(others.size)
        val newLoops = DoubleArray(size)
        val places = IntArray(size) { -1 }
        var at = 0
        for (c in 0 until size) {
            val first = at
            for (m in memberStarts[c] until memberStarts[c + 1]) {
                val node = members[m]
                newLoops[c] += loops[node]
                for (i in starts[node] until starts[node + 1]) {
                    val other = numbers[others[i]]
                    if (other == c) {
                        // seen from both of its nodes
                        newLoops[c] += weights[i] / 2
                    } else {
                        // the neighbors in the order in which they are first met: the nodes of the next level go by it
                        if (places[other] < first) {
                            places[other] = at
                            newOthers[at] = other
                            newWeights[at++] = 0.0
                        }
                        newWeights[places[other]] += weights[i]
                    }
                }
            }
            newStarts[c + 1] = at
        }
        return Level(newStarts, newOthers.copyOf(at), newWeights.copyOf(at), newLoops)
    }

    private companion object {
        const val LEAST_GAIN = 1e-12
    }
}
