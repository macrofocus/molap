/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graph

import kotlin.math.abs
import kotlin.math.ln

/**
 * The PageRank of the nodes of a graph: see [Graph.pageRank].
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
class PageRank internal constructor(
    /** The share of its time that the walker spends at each node: they add up to 1. */
    val ranks: DoubleArray,
    /** How many times the ranks were computed anew. */
    val iterations: Int,
    /** Whether the last one changed them by less than the tolerance, all the changes added up. */
    val isConverged: Boolean,
)

/**
 * The ranks by their definition, again and again until they change by less than the [tolerance]: each node adds up those that
 * lead [into] it, so that the result is the same whatever the number of processors.
 *
 * @param strengths the sum of the [weights] of the links that leave each node
 * @param starts where the walker starts anew, all the nodes if null
 */
@OptIn(ExperimentalGraphApi::class)
internal fun pageRankOf(into: Adjacency, weights: DoubleArray?, strengths: DoubleArray, damping: Double, starts: IntArray?, tolerance: Double, maximumIterations: Int?): PageRank {
    require(damping >= 0.0 && damping < 1.0) { "The damping is a number from 0 to less than 1, not $damping" }
    require(tolerance > 0.0) { "The tolerance is more than 0, not $tolerance" }
    require(maximumIterations == null || maximumIterations > 0) { "At least one iteration, not $maximumIterations" }
    // each iteration takes the damping of the change that is left, which is 2 at most
    val limit = maximumIterations ?: if (damping == 0.0) 2 else (ln(tolerance / 2) / ln(damping)).coerceIn(1.0, 250_000.0).toInt() + 2
    val n = strengths.size
    if (n == 0) return PageRank(DoubleArray(0), 0, true)
    val from = into.starts
    // beside the links of the nodes: read in one go
    val beside = weights?.let { DoubleArray(into.links.size) { i -> weights[into.links[i]] } }
    if (beside != null) bringInRange(into, beside, strengths)
    val jumps = if (starts == null) null else DoubleArray(n).also { jumps ->
        require(starts.isNotEmpty()) { "No node to start from" }
        val distinct = starts.distinct()
        for (node in distinct) jumps[node] = 1.0 / distinct.size
    }
    var ranks = jumps?.copyOf() ?: DoubleArray(n) { 1.0 / n }
    var next = DoubleArray(n)
    val shares = DoubleArray(n)
    var iterations = 0
    while (iterations < limit) {
        iterations++
        var lost = 0.0
        for (node in 0 until n) {
            if (strengths[node] > 0.0) shares[node] = ranks[node] / strengths[node] else lost += ranks[node]
        }
        val restart = 1.0 - damping + damping * lost
        val target = next
        overNodes(from) { a, b -> gather(a, b, from, into.others, beside, shares, damping, restart, jumps, target) }
        var change = 0.0
        for (node in 0 until n) change += abs(target[node] - ranks[node])
        next = ranks
        ranks = target
        if (change < tolerance) return PageRank(ranks, iterations, true)
    }
    return PageRank(ranks, iterations, false)
}

/**
 * Where the [weights] of the links that leave a node, beside those that lead [into] the others, are so large or small that their sum
 * or a quotient by it would leave the range of a Double, multiplies them by a power of 2: only their proportions count, and only
 * those of one node. The [strengths] of these nodes are added up again.
 */
private fun bringInRange(into: Adjacency, weights: DoubleArray, strengths: DoubleArray) {
    if (strengths.all { it == 0.0 || (it > 1e-200 && it < 1e300) }) return
    val largest = DoubleArray(strengths.size)
    for (i in weights.indices) if (weights[i] > largest[into.others[i]]) largest[into.others[i]] = weights[i]
    val factors = DoubleArray(strengths.size) { if (strengths[it] == 0.0 || (strengths[it] > 1e-200 && strengths[it] < 1e300)) 1.0 else toOne(largest[it]) }
    for (node in strengths.indices) if (factors[node] != 1.0) strengths[node] = 0.0
    for (node in strengths.indices) {
        for (i in into.starts[node] until into.starts[node + 1]) {
            val other = into.others[i]
            if (factors[other] == 1.0) continue
            weights[i] *= factors[other]
            if (other != node) strengths[other] += weights[i]
        }
    }
}

private fun gather(a: Int, b: Int, from: IntArray, others: IntArray, weights: DoubleArray?, shares: DoubleArray, damping: Double, restart: Double, jumps: DoubleArray?, target: DoubleArray) {
    val everywhere = restart / shares.size
    for (node in a until b) {
        var sum = 0.0
        if (weights == null) for (i in from[node] until from[node + 1]) { val other = others[i]; if (other != node) sum += shares[other] }
        else for (i in from[node] until from[node + 1]) { val other = others[i]; if (other != node) sum += shares[other] * weights[i] }
        target[node] = damping * sum + if (jumps == null) everywhere else restart * jumps[node]
    }
}
