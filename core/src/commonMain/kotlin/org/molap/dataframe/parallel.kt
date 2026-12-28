/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.time.TimeSource

/**
 * The [transform] of each element, in order: on the JVM computed in parallel (the common fork-join pool) when there is
 * more than one element and more than one processor, elsewhere (JS, Wasm: one thread) one after the other. For work
 * that is independent per element and large enough to pay for a thread (a column of a million values).
 */
expect fun <T, R> List<T>.mapInParallel(transform: (T) -> R): List<R>

/** The number of threads [mapInParallel] computes on: 1 where it computes one element after the other. */
internal expect val parallelProcessors: Int

/**
 * The bytes that all threads of [mapInParallel] may take together for what each keeps of its own, where that is much: with
 * those that they [hold] already.
 */
internal expect fun memoryOfThreads(hold: Long): Long

/**
 * Whether a frame's columns of numbers and codes are gathered in one parallel call over all their chunks
 * ([gatherColumnsInChunks]): on Kotlin/Native, where a call costs the waking of its threads; not on the JVM, where a
 * column per thread, each gathered in chunks, is faster (the joins of the db-benchmark 15 to 40 % slower the other way).
 */
internal expect val columnsGatheredAtOnce: Boolean

/**
 * [work] of the chunks from 0 until [chunks], by [mapInParallel]. The first time a [work] runs (each call site of
 * [overChunks] has a class of its own) where a JIT compiles it ([firstRunOf]), its chunks run one after the other until
 * one takes less than a twentieth of the time of the first (the compiled code has come), or a quarter of them have run;
 * then the others in parallel. A chunk is a long loop run a few times only: started on every thread at once, it ran in
 * the interpreter and the code that profiles, on every thread updating the same counters, and was compiled on the stack
 * before any chunk had ended, so that the compiled code took the end of the loop for a branch never taken and threw
 * itself away at the end of each chunk, back in the interpreter. Run on one thread first, as the sequential kernels did,
 * it is compiled at the cost of the sequential kernels.
 */
internal fun <R> chunksInParallel(chunks: Int, work: (chunk: Int) -> R): List<R> {
    if (chunks < 2 || !firstRunOf(work)) return List(chunks) { it }.mapInParallel(work)
    val results = ArrayList<R>(chunks)
    val most = maxOf(1, chunks / 4)
    var firstTime = 0L
    while (results.size < most) {
        val start = TimeSource.Monotonic.markNow()
        results.add(work(results.size))
        val time = start.elapsedNow().inWholeNanoseconds
        if (results.size == 1) firstTime = time else if (time * 20 < firstTime) break
    }
    val done = results.size
    results.addAll(List(chunks - done) { it + done }.mapInParallel(work))
    return results
}

/**
 * Calls [block] with the first rows from [from] until [to] while its code is not compiled yet, where code is compiled as
 * it runs (the JVM), one thread at a time, the others waiting; the row to go on from. The code of a block is told by the
 * class of its [key]: the block, or what else its code depends on (the state of a window). A block never waits for other
 * threads (no [mapInParallel] in it): they may be waiting for it.
 */
internal expect fun warmUp(from: Int, to: Int, size: Int, block: RowBlock, key: Any = block): Int

/**
 * What the modules of MOLAP share beside its API: it may change in any version.
 *
 * @author Luc Girardin
 */
@RequiresOptIn("Shared by the modules of MOLAP: it may change in any version.")
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
annotation class InternalMolapApi

/**
 * Calls [block] with the bounds of each [size] rows from [from] until [to], for the loops of the other modules of MOLAP
 * within [mapInParallel] ([inBlocks]): where code is compiled as it runs (the JVM), the first rows by one thread at a
 * time until it is, the others waiting. [block] never waits for other threads, and is the same code wherever it comes
 * from the same place.
 */
@InternalMolapApi
fun inBlocksOfRows(from: Int, to: Int, size: Int, block: (from: Int, to: Int) -> Unit) = inBlocks(from, to, size, { a, b -> block(a, b) }, block)

/** Whether [work] runs for the first time, where code is compiled as it runs (the JVM); false elsewhere. */
internal expect fun firstRunOf(work: Any): Boolean

/**
 * [work] over the indices from 0 until [n] in chunks of at least [minimum], computed in parallel where [mapInParallel]
 * is (the JVM), one after the other elsewhere; the results of the chunks in their order. For loops whose iterations are
 * independent (each writing its own elements of an array, or returning its own results).
 */
internal fun <R> inChunks(n: Int, minimum: Int = 512, work: (from: Int, to: Int) -> R): List<R> {
    if (n <= minimum) return listOf(work(0, n))
    val chunks = minOf(256, (n + minimum - 1) / minimum)
    val size = (n + chunks - 1) / chunks
    return (0 until n step size).toList().mapInParallel { from -> work(from, minOf(n, from + size)) }
}
