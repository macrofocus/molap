/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class, InternalMolapApi::class)

package org.molap.graph

import org.molap.dataframe.InternalMolapApi
import org.molap.dataframe.mapInParallel
import org.molap.dataframe.parallelProcessors
import java.util.concurrent.CompletableFuture
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A long computation shares the threads with the others of the program.
 */
class CentralityThreadsTest {
    /** One run of a second or more, far longer than one of its rounds. */
    @Test
    fun othersNeedNotWaitForTheEnd() {
        if (parallelProcessors < 2) return
        val random = Random(3)
        val n = 7_000
        val m = 70_000
        val graph = graphOfNumbers(n, IntArray(m) { random.nextInt(n) }, IntArray(m) { random.nextInt(n) }, directed = false)
        val computation = graph.centralityComputation(DoubleArray(m) { 1.0 + it % 100 })
        val run = CompletableFuture.runAsync { computation.run() }
        while (computation.taken == 0) Thread.sleep(1)
        var calls = 0
        while (!run.isDone) {
            List(2 * parallelProcessors) { it }.mapInParallel { it + 1 }
            if (!run.isDone) calls++
        }
        run.join()
        assertTrue(calls >= 4, "$calls calls beside the computation")
    }

    /** After an error on several threads one goes on after the last whole block; an error that it meets too ends the computation. */
    @Test
    fun errorOnSeveralThreads() {
        val random = Random(5)
        val n = 3_000
        val m = 30_000
        val graph = graphOfNumbers(n, IntArray(m) { random.nextInt(n) }, IntArray(m) { random.nextInt(n) }, directed = false)
        val expected = graph.centrality()
        val others = graph.structure().ways(Direction.BOTH).others
        val right = others[m]
        for (isLasting in listOf(false, true)) {
            val computation = graph.centralityComputationOn(8)
            repeat(2) { assertTrue(computation.step()) }
            assertEquals(8, computation.mostThreads)
            // a node that there is not
            others[m] = -1
            try {
                while (computation.mostThreads > 1) assertTrue(computation.step())
                assertFalse(computation.isDone)
                if (isLasting) {
                    assertFailsWith<IndexOutOfBoundsException> { computation.run() }
                    assertFailsWith<IllegalStateException> { computation.step() }
                    assertFailsWith<IllegalStateException> { computation.result() }
                }
            } finally {
                others[m] = right
            }
            if (isLasting) continue
            val found = computation.run()
            assertContentEquals(expected.betweenness, found.betweenness)
            assertContentEquals(expected.linkBetweenness, found.linkBetweenness)
            assertContentEquals(expected.closeness, found.closeness)
            assertEquals(expected.meanPathLength, found.meanPathLength)
        }
    }
}
