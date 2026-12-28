/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

actual fun <T, R> List<T>.mapInParallel(transform: (T) -> R): List<R> {
    if (size < 2 || Runtime.getRuntime().availableProcessors() < 2) return map(transform)
    val pool = ForkJoinPool.commonPool()
    // the first in this thread, the others in the pool
    val tasks = drop(1).map { element -> pool.submit<R> { transform(element) } }
    val first = transform(first())
    return listOf(first) + tasks.map { it.join() }
}


internal actual val parallelProcessors: Int get() = Runtime.getRuntime().availableProcessors()
// what is free by this can be less than what is, by the garbage that is not collected yet
internal actual fun memoryOfThreads(hold: Long): Long = Runtime.getRuntime().let { minOf(it.maxMemory() / 4, hold + (it.maxMemory() - it.totalMemory() + it.freeMemory()) / 2) }
internal actual val columnsGatheredAtOnce: Boolean get() = false

/** The classes of the work [chunksInParallel] has run. */
private val ran: MutableSet<Class<*>> = ConcurrentHashMap.newKeySet()

internal actual fun firstRunOf(work: Any): Boolean = ran.add(work.javaClass)

/**
 * How far the compiling of a [RowBlock] has come. The code that profiles a loop writes the counters of its method at each
 * row, the same ones on every thread: 48 threads of two processors in it at once were no faster than one, 50 to 120 ms
 * for ten million rows, until the optimised code came. So one thread at a time runs a block until it is compiled.
 */
private class Kernel {
    /** Whether the code has been compiled, as far as its times tell. */
    @Volatile var compiled = false

    /** Whether it has stayed so for [WATCHED_FOR]: nothing measured any more. */
    @Volatile var settled = false

    /**
     * Whether it is watched closely ([watchedClosely]): compiled as [LONGEST_WARM_UP] has it, not its times, and its rows long
     * ([WATCHED_ROW]), so that many threads would lose much in it if it is not.
     */
    @Volatile var closely = false

    /** The time all threads have run it since it was compiled. */
    val watched = AtomicLong()

    /** When it was compiled, and the time of a row (in 1/1024 ns) from which it is no longer. */
    @Volatile var compiledAt = 0L
    @Volatile var slow = Long.MAX_VALUE

    val lock = ReentrantLock()
    var calls = 0
    var nanos = 0L

    /** How many times in a row the block was twice as fast as the code that profiles. */
    var fast = 0

    /** The time of a row in the code that profiles, in 1/1024 ns. */
    var profiled = Long.MAX_VALUE

    /** The least [profiled] of all warm-ups: that of a thread not disturbed by others. */
    var alone = Long.MAX_VALUE

    /** The time others have disturbed the warm-up ([disturbed]). */
    var disturbedFor = 0L

    /** Whether [profiled] is that of an earlier warm-up. */
    var known = false

    /** How many times the compiled code was thrown away. */
    var again = 0

    fun compiled() {
        alone = minOf(alone, profiled)
        slow = slowFrom(alone)
        closely = fast < FAST_TIMES && alone >= WATCHED_ROW
        watched.set(0L)
        compiledAt = System.nanoTime()
        compiled = true
    }

    /**
     * Whether a row that takes [perRow] in a warm-up after the first tells that other threads are in the block still, at
     * the end of theirs, writing the same counters: the thread alone is a hundred times slower then, and its time does
     * not tell how far the compiling has come.
     */
    fun disturbed(perRow: Long, time: Long): Boolean {
        if (again == 0 || disturbedFor > LONGEST_DISTURBED || perRow <= slowFrom(alone)) return false
        disturbedFor += time
        return true
    }

    private fun slowFrom(profiled: Long) = if (profiled > Long.MAX_VALUE / SLOWER) Long.MAX_VALUE else maxOf(SLOW_ROW, profiled * SLOWER)

    /** To be warmed up again, its rows slow in a block begun at [start]. */
    fun again(start: Long) {
        lock.lock()
        try {
            // another thread has seen to it since
            if (!compiled || start < compiledAt) return
            if (++again > MOST_AGAIN) { settled = true; return }
            // its time in the code that profiles kept where the compiled code was told by it, to tell that again at once
            known = fast >= FAST_TIMES
            if (!known) profiled = Long.MAX_VALUE
            calls = 0
            nanos = 0L
            fast = 0
            disturbedFor = 0L
            compiled = false
        } finally {
            lock.unlock()
        }
    }
}

/** The kernels of a class of blocks: one for each class of keys (a block that calls a state is compiled for its class). */
private val kernels = object : ClassValue<ClassValue<Kernel>>() {
    override fun computeValue(type: Class<*>) = object : ClassValue<Kernel>() {
        override fun computeValue(type: Class<*>) = Kernel()
    }
}

internal actual fun warmUp(from: Int, to: Int, size: Int, block: RowBlock, key: Any): Int {
    val kernel = kernels.get(block.javaClass).get(key.javaClass)
    var i = from
    while (i < to && !kernel.settled) i = when {
        !kernel.compiled -> alone(kernel, i, to, size, block)
        kernel.closely -> watchedClosely(kernel, i, to, size, block)
        else -> watched(kernel, i, to, size, block)
    }
    return i
}

/** The rows from [from] on by one thread at a time, until the code of the [block] is compiled; the row to go on from. */
private fun alone(kernel: Kernel, from: Int, to: Int, size: Int, block: RowBlock): Int {
    // called with fewer rows at a time, to be called often enough sooner
    val few = maxOf(1, size / 64)
    kernel.lock.lock()
    try {
        var i = from
        while (i < to && !kernel.compiled) {
            val start = System.nanoTime()
            val end = minOf(to.toLong(), i + 16L * few).toInt()
            val first = i
            var time = 0L
            val calls = kernel.calls
            // sixteen calls, or fewer long ones
            while (i < end && time < LONGEST_WARM_UP / 16) {
                val next = minOf(end, i + few)
                block.rows(i, next)
                kernel.calls++
                i = next
                time = System.nanoTime() - start
            }
            val perRow = time * 1024 / (i - first)
            if (kernel.disturbed(perRow, time)) { kernel.calls = calls; continue }
            kernel.nanos += time
            // HotSpot asks for the code that profiles after some 200 calls, for the optimised code after some 600 of that
            if (kernel.known || kernel.calls >= PROFILED_CALLS) {
                if (!kernel.known && kernel.calls < PROFILED_CALLS * 2) kernel.profiled = minOf(kernel.profiled, perRow)
                else if (perRow * 2 >= kernel.profiled) kernel.fast = 0
                // several times in a row: once may be the loop replaced as it ran, its method not compiled yet
                else if (++kernel.fast == FAST_TIMES) kernel.compiled()
            }
            val longest = if (kernel.profiled <= FAST_ROW || minOf(kernel.profiled, perRow) >= LONG_ROW) LONGEST_WARM_UP_SHORT else LONGEST_WARM_UP
            if (!kernel.compiled && kernel.nanos > longest) {
                if (kernel.profiled == Long.MAX_VALUE) kernel.profiled = perRow
                kernel.compiled()
            }
        }
        return i
    } finally {
        kernel.lock.unlock()
    }
}

/**
 * The rows from [from] on, block after block, on any thread, as long as they are not much slower than one thread alone
 * was in the code that profiles. HotSpot throws compiled code away at the first value it has not been seen with (the
 * first null, two equal numbers), and every thread would be back in the code that profiles, writing the same counters:
 * 48 of them took 200 ms for what one does in 20 until it is compiled again. The row to go on from.
 */
private fun watched(kernel: Kernel, from: Int, to: Int, size: Int, block: RowBlock): Int {
    val first = System.nanoTime()
    var start = first
    var i = from
    var slow = 0
    while (i < to && kernel.compiled) {
        // measured several blocks at a time: the clock costs a few percent of a short one
        val next = minOf(to.toLong(), i + (if (slow == 0) BLOCKS_WATCHED else 1L) * size).toInt()
        var at = i
        while (at < next) {
            val stop = if (next - at > size) at + size else next
            block.rows(at, stop)
            at = stop
        }
        val end = System.nanoTime()
        // twice in a row: a thread may have been set aside once
        if ((end - start) * 1024 / (next - i) <= kernel.slow || (next - i) * 2 < size) slow = 0
        else if (++slow == 2) { kernel.again(start); slow = 0 }
        i = next
        start = end
    }
    if (kernel.compiled && kernel.watched.addAndGet(start - first) > WATCHED_FOR) kernel.settled = true
    return i
}

/**
 * [watched] for a block of long rows that is taken to be compiled, its times not telling ([Kernel.closely]): measured
 * block by block, and in parts of one after a slow one, each thread looking after each whether another has found it slow.
 * In the code that profiles, on every thread at once, a row can take a hundred times as long as on one: a thread that
 * looked every four blocks was in there for 100 ms (112 threads). A function of its own: [watched] is as fast as it is
 * short, for the blocks that take less than a microsecond.
 */
private fun watchedClosely(kernel: Kernel, from: Int, to: Int, size: Int, block: RowBlock): Int {
    val part = maxOf(1, size / 4)
    val first = System.nanoTime()
    var start = first
    var i = from
    var slow = 0
    while (i < to && kernel.compiled) {
        val rows = if (slow == 0) size else part
        val next = if (to - i > rows) i + rows else to
        block.rows(i, next)
        val end = System.nanoTime()
        // twice in a row: a thread may have been set aside once
        if ((end - start) * 1024 / (next - i) <= kernel.slow || (next - i) * 2 < rows) slow = 0
        else if (++slow == 2) { kernel.again(start); slow = 0 }
        i = next
        start = end
    }
    if (kernel.compiled && kernel.watched.addAndGet(start - first) > WATCHED_FOR) kernel.settled = true
    return i
}

private const val PROFILED_CALLS = 512
private const val FAST_TIMES = 4

/** The time after which a block is taken to be compiled, its time per row (bound by memory) not telling. */
private const val LONGEST_WARM_UP = 15_000_000L

/**
 * That of a block whose rows take no more than [FAST_ROW] (8 ns, in 1/1024 ns) in the code that profiles: compiled, it is
 * hardly faster and soon there, and one thread would do most of the rows meanwhile. And of one whose rows take [LONG_ROW]
 * (a microsecond) or more, each with loops of its own (over the rows of a group), compiled within the first calls, before
 * the times are compared. Not where many threads would write the same counters should it not be there yet: the more of
 * them, the longer each waits.
 */
private val LONGEST_WARM_UP_SHORT = if (Runtime.getRuntime().availableProcessors() > 32) LONGEST_WARM_UP else 5_000_000L
private const val FAST_ROW = 8 * 1024L
private const val LONG_ROW = 1024 * 1024L

/** For how long, on all threads together, the times of a block are measured after it is compiled ([watched]): 15 ms on each. */
private val WATCHED_FOR = 15_000_000L * Runtime.getRuntime().availableProcessors()
private const val BLOCKS_WATCHED = 4L

/** The time of a row on one thread, in 1/1024 ns, from which its block is watched closely ([watchedClosely]). */
private const val WATCHED_ROW = 50 * 1024L

/** For how long a warm-up waits at most for the other threads to have left the block. */
private const val LONGEST_DISTURBED = 30_000_000L

/**
 * How many times slower than in the code that profiles, on one thread, a row is when its compiled code is gone and many
 * threads write the counters, and the least it is then, in 1/1024 ns (rows slower for the memory all threads wait for,
 * or on a slower core, are not).
 */
private const val SLOWER = 6
private const val SLOW_ROW = 100 * 1024L

/** How many times a block is warmed up again at most. */
private const val MOST_AGAIN = 4

internal actual fun sortedByString(strings: List<String>): IntArray {
    val values = strings.toTypedArray()
    val indices = Array(values.size) { it }
    val comparator = Comparator<Int> { a, b -> values[a].compareTo(values[b]) }
    // stable both: equal strings keep their order
    if (values.size >= 1 shl 13 && Runtime.getRuntime().availableProcessors() > 1) java.util.Arrays.parallelSort(indices, comparator)
    else java.util.Arrays.sort(indices, comparator)
    return IntArray(indices.size) { indices[it] }
}
