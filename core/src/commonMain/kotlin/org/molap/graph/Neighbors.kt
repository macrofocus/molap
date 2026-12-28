/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graph

import org.molap.dataframe.ParallelGroups
import org.molap.dataframe.mapInParallel

/**
 * The nodes linked to each node whatever the direction, each once, without itself, by increasing number: those of a node
 * from starts[node] until starts[node + 1].
 *
 * @param directions of each: [TO_IT] if a link leads from the node to it, [FROM_IT] if one leads back, or both
 * @author Luc Girardin
 */
internal class Neighbors private constructor(
    private val outgoing: Adjacency,
    private val incoming: Adjacency,
    val starts: IntArray,
    val others: IntArray,
    val directions: ByteArray,
) {
    val nodeCount: Int get() = starts.size - 1

    fun count(node: Int): Int = starts[node + 1] - starts[node]

    /**
     * The sum of the [weights] of the links between each node and each of its neighbors, beside [others]: those of the
     * links from the node first, then those to it, in the order of the table.
     */
    fun sums(weights: DoubleArray?): DoubleArray {
        val sums = DoubleArray(others.size)
        val at = IntArray(nodeCount) { starts[it] - 1 }
        val last = IntArray(nodeCount) { -1 }
        forEachPair(outgoing, incoming) { node, other, link, _ ->
            if (last[node] != other) {
                last[node] = other
                at[node]++
            }
            sums[at[node]] += if (weights == null) 1.0 else weights[link]
        }
        return sums
    }

    companion object {
        const val TO_IT: Byte = 1
        const val FROM_IT: Byte = 2

        fun of(nodeCount: Int, outgoing: Adjacency, incoming: Adjacency): Neighbors {
            val starts = IntArray(nodeCount + 1)
            val last = IntArray(nodeCount) { -1 }
            forEachPair(outgoing, incoming) { node, other, _, _ ->
                if (last[node] != other) {
                    last[node] = other
                    starts[node + 1]++
                }
            }
            for (node in 0 until nodeCount) starts[node + 1] += starts[node]
            val others = IntArray(starts[nodeCount])
            val directions = ByteArray(others.size)
            val at = IntArray(nodeCount) { starts[it] - 1 }
            last.fill(-1)
            forEachPair(outgoing, incoming) { node, other, _, direction ->
                if (last[node] != other) {
                    last[node] = other
                    others[++at[node]] = other
                }
                directions[at[node]] = (directions[at[node]].toInt() or direction.toInt()).toByte()
            }
            return Neighbors(outgoing, incoming, starts, others, directions)
        }

        /** Each link from both of its nodes, those to the node of the smallest number first: the neighbors of each node come sorted. */
        private inline fun forEachPair(outgoing: Adjacency, incoming: Adjacency, action: (node: Int, other: Int, link: Int, direction: Byte) -> Unit) {
            for (other in 0 until outgoing.starts.size - 1) {
                for (i in incoming.starts[other] until incoming.starts[other + 1]) {
                    if (incoming.others[i] != other) action(incoming.others[i], other, incoming.links[i], TO_IT)
                }
                for (i in outgoing.starts[other] until outgoing.starts[other + 1]) {
                    if (outgoing.others[i] != other) action(outgoing.others[i], other, outgoing.links[i], FROM_IT)
                }
            }
        }
    }
}

/**
 * [work] over the nodes, whose links are from [starts], in parts of about as many links, in parallel where there are many:
 * its results in the order of the nodes. What is computed for a node must not depend on the parts.
 */
internal fun <R> overNodes(starts: IntArray, maximumParts: Int = ParallelGroups.MAXIMUM_CHUNKS, work: (from: Int, to: Int) -> R): List<R> {
    val nodeCount = starts.size - 1
    val links = starts[nodeCount]
    val parts = if (ParallelGroups.worth(links)) minOf(ParallelGroups.chunks(links), maximumParts).coerceAtLeast(1) else 1
    if (parts == 1) return listOf(work(0, nodeCount))
    val bounds = IntArray(parts + 1)
    for (part in 1 until parts) {
        val target = (links.toLong() * part / parts).toInt()
        var low = bounds[part - 1]
        var high = nodeCount
        while (low < high) {
            val middle = (low + high) ushr 1
            if (starts[middle] < target) low = middle + 1 else high = middle
        }
        bounds[part] = low
    }
    bounds[parts] = nodeCount
    return List(parts) { it }.mapInParallel { work(bounds[it], bounds[it + 1]) }
}
