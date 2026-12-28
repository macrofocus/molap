/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graph

import org.molap.dataframe.mapInParallel
import org.molap.dataframe.memoryOfThreads
import org.molap.dataframe.parallelProcessors
import org.molap.platform.Monitor
import org.molap.platform.lock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * What the shortest paths between the nodes of a graph tell: see [Graph.centrality].
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
class Centrality internal constructor(
    /** For each node, the share of the pairs of other nodes whose shortest path passes through it, or their part of it if they have several. */
    val betweenness: DoubleArray,
    /** For each row of the table of links, the share of the pairs of nodes whose shortest path takes it. */
    val linkBetweenness: DoubleArray,
    /** For each node, the mean over the others of 1 / the length of the shortest path from there to it, 0 where there is none. */
    val closeness: DoubleArray,
    /** The largest number of links that the way with the fewest takes between two nodes, among those that have a way. */
    val diameter: Int,
    /** The mean of these numbers, NaN if no two nodes have a way between them. */
    val meanPathLength: Double,
    /** Whether the paths were taken from some of the nodes only: these are estimates then, and the diameter is a lower bound. */
    val isSampled: Boolean,
) {
    internal fun copy() = Centrality(betweenness.copyOf(), linkBetweenness.copyOf(), closeness.copyOf(), diameter, meanPathLength, isSampled)
}

/**
 * The computation of the [Centrality] of a graph as it was when it was made, from the nodes one after the other ([step]), so that
 * a long one can show its progress and be stopped: `val c = graph.centralityComputation(); while (c.step()) { … }; c.result()`.
 *
 * The shortest paths from a node are found by the lengths of the links (Dijkstra) or their number, and their shares passed
 * back from the farthest node to the nearest (Brandes, 2001 and 2008). On the JVM and native, several threads take the paths from
 * several nodes at a time. The result is the same to the last digit, however many they are: the shares are added up in blocks of
 * nodes that do not depend on the threads, and the blocks in their order.
 *
 * One thread at a time may call it.
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
class CentralityComputation internal constructor(
    nodeCount: Int,
    linkRows: Int,
    private val out: Adjacency,
    private val into: Adjacency,
    private val lengths: DoubleArray?,
    samples: Int?,
    threads: Int = parallelProcessors,
) {
    private val n = nodeCount

    /** How many nodes the paths are taken from: all of them, or some at equal distances. */
    private val count: Int

    /**
     * The shares of the first nodes are added up together, those of the others in blocks of [blockSize], then the blocks. How many
     * are the first tells how much the paths reach, once known: 0 before. Both never depend on the threads, as the last digits do on them.
     */
    private var first = 0
    private var blockSize = 0
    private var firstWork = 0L

    /** How many threads are of use: one after an error on several of them, which the lack of memory for them can be. */
    internal var mostThreads = maxOf(1, threads)
        private set

    /** What a thread keeps, in bytes: the shares twice, and what it needs to find the paths. */
    private val memoryOfThread = 2 * (20L * n + 8L * linkRows) + 60L * n

    /** The nodes whose shares are in the [total], or in [begun]. */
    internal var taken = 0
        private set
    private val total = Shares(n, linkRows)

    /** The shares of the block that the calling thread is in alone, but of the first. */
    private var begun: Shares? = null

    // for the threads, under the monitor
    private val monitor = Monitor()
    private val freePaths = ArrayList<PathsFromNode>()
    private val freeShares = ArrayList<Shares>()
    private var sharesMade = 0

    /** How many [Shares] there are at most beside the [total]: some blocks wait for one before them. */
    private var mostShares = 1
    private var claimed = 0
    private var isRoundOver = false
    private var failure: Throwable? = null
    private var isAdding = false
    private val finished = HashMap<Int, Shares>()

    /** Whether an error came while the calling thread was at a node: the sums can hold a part of it. */
    private var isFailed = false

    init {
        require(samples == null || samples > 0) { "At least one node to take the paths from, not $samples" }
        count = minOf(samples ?: n, n)
    }

    val isDone: Boolean get() = taken >= count

    /** How far the computation is, from 0 to 100. */
    val progressPercent: Int get() = if (count == 0) 100 else (taken * 100L / count).toInt()

    /**
     * Takes the paths from the next node, or on several threads from as many as they can in a short time (about 20 ms, or a
     * few nodes for each thread if one takes longer): whether there are more.
     */
    fun step(): Boolean {
        if (isDone) return false
        advance(ROUND)
        return !isDone
    }

    /** Runs to the end. */
    fun run(): Centrality {
        // not all in one: the threads are those of every other parallel work too, which would wait for the end
        while (!isDone) advance(LONG_ROUND)
        return result()
    }

    private fun advance(time: Duration) {
        requireWhole()
        if (mostThreads > 1 && first == 0) {
            // the first nodes on this thread: in a graph of small parts, these are all before other threads have begun
            while (!isDone && first == 0) one()
            return
        }
        // as many threads as there is memory for: looked at anew, as what is free can be garbage that is still to be collected
        val threads = if (mostThreads == 1 || begun != null) 1 else minOf(mostThreads.toLong(), memoryOfThreads(freePaths.size * memoryOfThread) / memoryOfThread).toInt()
        if (threads <= 1) return one()
        val before = taken
        round(threads, time)
        if (taken == before) mostThreads = 1
    }

    private fun requireWhole() = check(!isFailed) { "An error has ended this computation before" }

    private fun source(k: Int): Int = (k.toLong() * n / count).toInt()

    /** The next node, on this thread. */
    private fun one() {
        // until it is through
        isFailed = true
        val paths = freePaths.firstOrNull() ?: PathsFromNode(n, out, into, lengths).also { freePaths.add(it) }
        // into the total at once where it comes to the same: the first nodes, and a block of a single one
        val shares = if (first == 0 || blockSize == 1) total else begun ?: (freeShares.removeLastOrNull() ?: newShares()).also { begun = it }
        val work = paths.take(source(taken++), shares)
        if (first == 0) {
            firstWork += work
            if (firstWork >= FIRST_WORK) endFirst()
        } else if (shares !== total && ((taken - first) % blockSize == 0 || taken == count)) {
            begun = null
            total.add(shares, into)
            freeShares.add(shares)
        }
        isFailed = false
    }

    private fun endFirst() {
        first = taken
        // fewer where a node takes long, so that a round, in which each thread ends its block, does not
        val largest = (2L * LARGEST_BLOCK * FIRST_WORK * first / firstWork).toInt().coerceIn(2, LARGEST_BLOCK)
        blockSize = first.coerceIn((count / 256).coerceIn(1, largest), maxOf(largest, count / 1024))
        mostThreads = minOf(mostThreads.toLong(), (count - taken + blockSize - 1L) / blockSize).toInt().coerceAtLeast(1)
    }

    /** Some blocks on the [threads], until the [time] is over; at least one for each thread that comes in time. */
    private fun round(threads: Int, time: Duration) {
        val start = TimeSource.Monotonic.markNow()
        isRoundOver = false
        claimed = (taken - first) / blockSize
        mostShares = 2 * threads
        // if this throws, some threads may still be at work
        isFailed = true
        List(threads) { it }.mapInParallel {
            try {
                work { start.elapsedNow() > time }
            } catch (e: Throwable) {
                // its block will be missing, and the others need not go on
                lock(monitor) {
                    failure = e
                    isRoundOver = true
                }
            }
        }
        failure?.let { e ->
            // the total broken off
            if (isAdding) throw e
            // else it holds whole blocks: this thread goes on alone after them, and meets the error again if it was not for the memory
            failure = null
            mostThreads = 1
            finished.clear()
            freePaths.clear()
            freeShares.clear()
            sharesMade = 0
        }
        isFailed = false
    }

    private fun work(isTimeOver: () -> Boolean) {
        val paths = lock(monitor) { freePaths.removeLastOrNull() } ?: orNull { PathsFromNode(n, out, into, lengths) } ?: return
        while (true) {
            var block = -1
            val shares = lock(monitor) {
                if (isRoundOver || first + claimed * blockSize.toLong() >= count) null else takeShares().also {
                    // too many wait for a slow block: a new round once it is there
                    if (it == null) isRoundOver = true else block = claimed++
                }
            } ?: break
            for (k in first + block * blockSize until minOf(count.toLong(), first + (block + 1L) * blockSize).toInt()) paths.take(source(k), shares)
            add(block, shares)
            if (isTimeOver()) lock(monitor) { isRoundOver = true }
        }
        lock(monitor) { freePaths.add(paths) }
    }

    private fun takeShares(): Shares? = freeShares.removeLastOrNull() ?: if (sharesMade >= mostShares) null else orNull { newShares() }

    private fun newShares() = Shares(n, total.linkBetweenness.size).also { sharesMade++ }

    /** What [make] allocates, or null if there is no memory: the other threads go on without this one. */
    private inline fun <T> orNull(make: () -> T): T? = try {
        make()
    } catch (_: Throwable) {
        null
    }

    /** Adds the [shares] of the [block] to the [total] once those before it are there, and those that waited for it. */
    private fun add(block: Int, shares: Shares) {
        lock(monitor) { finished[block] = shares }
        while (true) {
            // one thread adds, without keeping the others waiting
            val next = lock(monitor) { if (isAdding) null else finished.remove((taken - first) / blockSize)?.also { isAdding = true } } ?: return
            total.add(next, into)
            lock(monitor) {
                taken = minOf(count.toLong(), taken.toLong() + blockSize).toInt()
                isAdding = false
                freeShares.add(next)
            }
        }
    }

    /** What the paths from the nodes taken so far tell. */
    fun result(): Centrality {
        requireWhole()
        // each node taken stands for as many
        val sample = n.toDouble() / maxOf(taken, 1)
        val nodeScale = if (n > 2) sample / ((n - 1.0) * (n - 2.0)) else 0.0
        val linkScale = if (n > 1) sample / (n * (n - 1.0)) else 0.0
        val nearnessScale = if (n > 1) sample / (n - 1.0) else 0.0
        val begun = begun
        fun scaled(sums: DoubleArray, more: DoubleArray?, scale: Double) = DoubleArray(sums.size) { (if (more == null) sums[it] else sums[it] + more[it]) * scale }
        val pairs = total.pairs + (begun?.pairs ?: 0L)
        return Centrality(
            scaled(total.betweenness, begun?.betweenness, nodeScale),
            scaled(total.linkBetweenness, begun?.linkBetweenness, linkScale),
            scaled(total.nearness, begun?.nearness, nearnessScale),
            maxOf(total.diameter, begun?.diameter ?: 0),
            if (pairs > 0) (total.hopsSum + (begun?.hopsSum ?: 0.0)) / pairs else Double.NaN,
            taken < n,
        )
    }

    private companion object {
        /** So many nodes that adding up their shares takes little time beside finding them, and few enough to stop soon. */
        const val LARGEST_BLOCK = 8

        /** The nodes and links that the paths from the first nodes look at: a few milliseconds. */
        const val FIRST_WORK = 1_500_000L
        val ROUND = 20.milliseconds
        val LONG_ROUND = 40.milliseconds
    }
}

/**
 * What the shortest paths from some nodes add to the [Centrality].
 *
 * @author Luc Girardin
 */
private class Shares(private val n: Int, links: Int) {
    val betweenness = DoubleArray(n)
    val linkBetweenness = DoubleArray(links)
    val nearness = DoubleArray(n)
    var diameter = 0
    var hopsSum = 0.0
    var pairs = 0L

    /** The nodes that were reached: often few of many. */
    private val nodes = IntArray(n)
    private var count = 0

    fun reached(hops: Int) {
        hopsSum += hops
        pairs++
        if (hops > diameter) diameter = hops
    }

    fun near(node: Int, nearness: Double) {
        if (this.nearness[node] == 0.0 && count < n) nodes[count++] = node
        this.nearness[node] += nearness
    }

    /** Adds the [other] ones, and makes them nothing. Links have a share only if they lead [into] a node that was reached. */
    fun add(other: Shares, into: Adjacency) {
        if (other.count > n / 8) {
            move(other.betweenness, betweenness)
            move(other.linkBetweenness, linkBetweenness)
            move(other.nearness, nearness)
        } else for (k in 0 until other.count) {
            val node = other.nodes[k]
            betweenness[node] += other.betweenness[node]
            other.betweenness[node] = 0.0
            nearness[node] += other.nearness[node]
            other.nearness[node] = 0.0
            for (i in into.starts[node] until into.starts[node + 1]) {
                val link = into.links[i]
                linkBetweenness[link] += other.linkBetweenness[link]
                other.linkBetweenness[link] = 0.0
            }
        }
        other.count = 0
        hopsSum += other.hopsSum
        other.hopsSum = 0.0
        pairs += other.pairs
        other.pairs = 0L
        diameter = maxOf(diameter, other.diameter)
        other.diameter = 0
    }

    private fun move(from: DoubleArray, to: DoubleArray) {
        for (i in to.indices) to[i] += from[i]
        from.fill(0.0)
    }
}

/**
 * The shortest paths from one node after the other, on one thread: what it keeps from one for the next.
 *
 * @author Luc Girardin
 */
private class PathsFromNode(n: Int, private val out: Adjacency, private val into: Adjacency, private val lengths: DoubleArray?) {
    private var shares: Shares = NONE
    private val distance = DoubleArray(if (lengths == null) 0 else n) { Double.POSITIVE_INFINITY }
    private val hops = IntArray(n) { -1 }
    private val paths = DoubleArray(n)
    private val dependency = DoubleArray(n)
    private val order = IntArray(n)
    private val place = IntArray(distance.size)
    private val steps = IntArray(distance.size)

    /** Rarely more than one for a node: it grows if they are. */
    private var last = IntArray(distance.size)
    private val lastEnds = IntArray(distance.size)
    private val limits = IntArray(n)
    private var isLimited = false
    private var looked = 0L
    private val heap = NodeHeap(16)

    /** Adds what the paths from the [source] tell to the [shares]: the number of nodes and links it looked at. */
    fun take(source: Int, shares: Shares): Long {
        this.shares = shares
        looked = 0L
        if (lengths == null) {
            byNumber(source, count = true)
        } else {
            byLength(source, lengths)
            byNumber(source, count = false)
        }
        this.shares = NONE
        return looked
    }

    private fun byLength(source: Int, lengths: DoubleArray) {
        distance[source] = 0.0
        steps[source] = 0
        var visited = 0
        heap.push(source, 0.0)
        while (!heap.isEmpty) {
            val d = heap.topKey
            val node = heap.pop()
            if (d > distance[node]) continue
            place[node] = visited
            order[visited++] = node
            for (i in out.starts[node] until out.starts[node + 1]) {
                val there = d + lengths[out.links[i]]
                val other = out.others[i]
                if (there < distance[other]) {
                    distance[other] = there
                    steps[other] = steps[node] + 1
                    heap.push(other, there)
                }
            }
        }
        paths[source] = 1.0
        // the links by which the shortest paths come to each node, those of one after those of the other
        var found = 0
        for (k in 1 until visited) {
            val node = order[k]
            for (i in into.starts[node] until into.starts[node + 1]) {
                val before = into.others[i]
                // from a node reached earlier, which a tiny length alone does not tell
                if (place[before] < k && isSame(distance[before] + lengths[into.links[i]], distance[node], maxOf(steps[before] + 1, steps[node]))) {
                    if (found == last.size) last = last.copyOf(minOf(2L * found, into.links.size.toLong()).toInt())
                    last[found++] = i
                    count(before, node)
                }
            }
            limit(node)
            lastEnds[k] = found
        }
        for (k in visited - 1 downTo 1) {
            val node = order[k]
            shares.near(node, 1.0 / distance[node])
            val share = (1.0 + dependency[node]) / paths[node]
            for (f in lastEnds[k - 1] until lastEnds[k]) pass(share, into.others[last[f]], node, into.links[last[f]])
            shares.betweenness[node] += dependency[node]
        }
        for (k in 0 until visited) distance[order[k]] = Double.POSITIVE_INFINITY
        setBack(visited)
    }

    /**
     * Whether a way, which is never shorter than the [shortest], is as long but for the rounding: 0.1 + 0.2 + 0.3 is not
     * 0.3 + 0.2 + 0.1. Each of the [links] of both adds an error of half a unit of the last digit of the sum at most. An infinite
     * one, if there is no way through or to the node before, never is.
     */
    private fun isSame(length: Double, shortest: Double, links: Int): Boolean =
        length == shortest || (length < Double.POSITIVE_INFINITY && length - shortest <= shortest * (links * ROUNDING))

    /** By the number of links: [count]s the paths, or only how many links the ways take. */
    private fun byNumber(source: Int, count: Boolean) {
        if (count) paths[source] = 1.0
        hops[source] = 0
        var visited = 0
        order[visited++] = source
        var head = 0
        while (head < visited) {
            val node = order[head++]
            if (count) limit(node)
            looked += 1 + out.starts[node + 1] - out.starts[node]
            for (i in out.starts[node] until out.starts[node + 1]) {
                // no way through
                if (lengths != null && lengths[out.links[i]] == Double.POSITIVE_INFINITY) continue
                val other = out.others[i]
                if (hops[other] < 0) {
                    hops[other] = hops[node] + 1
                    order[visited++] = other
                    shares.reached(hops[other])
                }
                if (count && hops[other] == hops[node] + 1) count(node, other)
            }
        }
        if (count) for (k in visited - 1 downTo 1) {
            val node = order[k]
            shares.near(node, 1.0 / hops[node])
            val share = (1.0 + dependency[node]) / paths[node]
            for (i in into.starts[node] until into.starts[node + 1]) {
                val before = into.others[i]
                // -1 if not reached, which is before none but the source, that has none before it
                if (hops[before] == hops[node] - 1) pass(share, before, node, into.links[i])
            }
            shares.betweenness[node] += dependency[node]
        }
        for (k in 0 until visited) hops[order[k]] = -1
        if (count) setBack(visited)
    }

    /** Ready for the next source: only the nodes [visited], as they may be few of many. */
    private fun setBack(visited: Int) {
        for (k in 0 until visited) {
            val node = order[k]
            paths[node] = 0.0
            dependency[node] = 0.0
            if (isLimited) limits[node] = 0
        }
        isLimited = false
    }

    /**
     * Two links after two links after two links: the paths double at each step, and soon are more than a Double holds. The
     * number of those to the [node], once it is known, is therefore kept as [paths] times 2^512 to the power of its [limits].
     */
    private fun limit(node: Int) {
        if (paths[node] > LARGE) {
            paths[node] *= SMALL
            limits[node]++
            isLimited = true
        }
    }

    /** The paths to the [node] go on to the [other]. */
    private fun count(node: Int, other: Int) {
        if (isLimited) {
            // of two numbers so far apart the smaller one does not matter
            val more = limits[node] - limits[other]
            if (more > 0) {
                paths[other] = if (more == 1) paths[other] * SMALL else 0.0
                limits[other] = limits[node]
            } else if (more < 0) {
                if (more == -1) paths[other] += paths[node] * SMALL
                return
            }
        }
        paths[other] += paths[node]
    }

    private fun pass(share: Double, before: Int, node: Int, link: Int) {
        var part = paths[before] * share
        if (isLimited && limits[before] != limits[node]) part = if (limits[node] - limits[before] == 1) part * SMALL else 0.0
        shares.linkBetweenness[link] += part
        dependency[before] += part
    }

    private companion object {
        val NONE = Shares(0, 0)

        /** Of two ways, for each link: 2^-52. */
        const val ROUNDING = 2.220446049250313e-16

        /** 2^512 and its inverse: a factor that changes no digit. */
        const val LARGE = 1.3407807929942597e154
        const val SMALL = 7.458340731200207e-155
    }
}
