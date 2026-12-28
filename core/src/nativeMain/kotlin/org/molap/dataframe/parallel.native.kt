/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ObsoleteWorkersApi::class, ExperimentalForeignApi::class, ExperimentalNativeApi::class)

package org.molap.dataframe

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlin.concurrent.AtomicInt
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker

/**
 * A [mapInParallel]: its elements claimed one at a time by the threads that help, by [next]; [remaining] those not yet
 * done (its results visible to who reads it at 0: atomics order what was written before them).
 */
private class Call(val count: Int, val work: (Int) -> Any?) {
    val next = AtomicInt(0)
    val remaining = AtomicInt(count)
    val results = arrayOfNulls<Result<Any?>>(count)

    val claimed: Boolean get() = next.value >= count

    /** Runs elements of this call until none is left to claim. */
    fun help() {
        while (true) {
            val i = next.getAndIncrement()
            if (i >= count) return
            results[i] = runCatching { work(i) }
            if (remaining.decrementAndGet() == 0) Pool.finished()
        }
    }
}

/**
 * A mutex of the [Pool], never released (pthreads; on Windows those of winpthreads, whose types differ).
 *
 * @author Luc Girardin
 */
internal expect class PoolLock() {
    fun lock()
    fun unlock()
}

/**
 * A condition variable of the [Pool], never released.
 *
 * @author Luc Girardin
 */
internal expect class PoolCondition() {
    /** Waits for a signal, [lock] held (released while waiting). */
    fun await(lock: PoolLock)
    fun signal()
    fun broadcast()
}

/**
 * The threads of [mapInParallel], one per processor but one, started at the first call, and the queue of the calls
 * whose elements they take. A thread waiting for its call to be done runs elements of the other calls queued
 * meanwhile (another caller's, or of a call inside an element) rather than blocking: so a [mapInParallel] inside an
 * element is parallel too, and never waits for threads that are all waiting themselves; and callers on any number of
 * threads at once (the concurrent tests of Swift) only queue their calls and help. The lock is taken to queue a call,
 * to find one or to sleep, not for each element.
 */
private object Pool {
    private val processors = Platform.getAvailableProcessors()
    /**
     * The threads used at most, the caller's included: the environment variable MOLAP_NUM_THREADS when it is a positive
     * number (read once, at the first parallel call), else one per processor. The R package sets it to 2 under
     * R CMD check, whose policy allows no more.
     */
    private val threads = platform.posix.getenv("MOLAP_NUM_THREADS")?.toKString()?.trim()?.toIntOrNull()
        ?.takeIf { it > 0 }?.let { minOf(it, processors) } ?: processors
    val size = maxOf(0, threads - 1)
    private val lock = PoolLock()
    /** Signalled when a call is queued. */
    private val queued = PoolCondition()
    /** Broadcast when a call is done. */
    private val done = PoolCondition()
    private val queue = ArrayList<Call>()
    private var started = false

    /** Under the lock: the first call queued with elements to claim, the claimed ones dropped. */
    private fun firstUnclaimed(): Call? {
        while (queue.isNotEmpty()) {
            val call = queue[0]
            if (!call.claimed) return call
            queue.removeAt(0)
        }
        return null
    }

    /** The loop of a thread of the pool: the elements of the first call queued, forever. */
    private fun serve() {
        while (true) {
            lock.lock()
            var call = firstUnclaimed()
            while (call == null) {
                queued.await(lock)
                call = firstUnclaimed()
            }
            lock.unlock()
            call.help()
        }
    }

    fun submit(call: Call) {
        lock.lock()
        if (!started) {
            started = true
            repeat(size) { k -> Worker.start(name = "molap-parallel-$k").execute(TransferMode.SAFE, { }) { serve() } }
        }
        queue.add(call)
        // as many threads woken as can take an element (the caller takes one)
        repeat(minOf(size, call.count - 1)) { queued.signal() }
        lock.unlock()
    }

    fun finished() {
        lock.lock()
        done.broadcast()
        lock.unlock()
    }

    /** Helps the [call], then the others queued until it is done. */
    fun await(call: Call) {
        call.help()
        while (call.remaining.value > 0) {
            lock.lock()
            val other = firstUnclaimed()
            if (other == null && call.remaining.value > 0) done.await(lock)
            lock.unlock()
            other?.help()
        }
    }
}

/**
 * The elements on the threads of the library, this thread taking its share, as the JVM does with its fork-join pool,
 * nested calls included (see [Pool]); in sequence with one processor.
 */
actual fun <T, R> List<T>.mapInParallel(transform: (T) -> R): List<R> {
    if (size < 2 || Pool.size == 0) return map(transform)
    val call = Call(size) { transform(this[it]) }
    Pool.submit(call)
    // every element done before an exception is thrown, so that none is left running on what it would change
    Pool.await(call)
    @Suppress("UNCHECKED_CAST")
    return call.results.map { it!!.getOrThrow() as R }
}

internal actual val parallelProcessors: Int get() = Pool.size + 1
internal actual fun memoryOfThreads(hold: Long): Long = 1L shl 30
internal actual val columnsGatheredAtOnce: Boolean get() = true

internal actual fun firstRunOf(work: Any): Boolean = false

internal actual fun warmUp(from: Int, to: Int, size: Int, block: RowBlock, key: Any): Int = from


internal actual fun sortedByString(strings: List<String>): IntArray = strings.indices.sortedWith { a, b -> strings[a].compareTo(strings[b]) }.toIntArray()
