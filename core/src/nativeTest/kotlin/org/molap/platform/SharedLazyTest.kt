/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ObsoleteWorkersApi::class, ExperimentalAtomicApi::class)

package org.molap.platform

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.native.concurrent.FutureState
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class SharedLazyTest {
    /**
     * Many threads that ask at once for values not computed yet: each computed once, and every thread gets it. The deadline is for
     * a lock left taken, as that of Kotlin/Native's `lazy` is where two threads have the same hash (libmolap on Linux with 112
     * threads, one start in ten; not seen with this test on macOS).
     */
    @Test
    fun manyThreadsAtOnce() {
        val threads = 128
        val values = 2_000
        val computed = AtomicInt(0)
        // long enough to compute for the others to come and wait
        val lazies = List(values) { i ->
            sharedLazy { computed.incrementAndFetch(); var x = i; repeat(20_000) { x = x * 31 + it }; intArrayOf(i, x) }
        }
        val ready = AtomicInt(0)
        val workers = List(threads) { Worker.start() }
        val futures = workers.map { worker ->
            worker.execute(TransferMode.SAFE, { lazies to ready }) { (lazies, ready) ->
                ready.incrementAndFetch()
                while (ready.load() < 128) platform.posix.usleep(10u)
                lazies.sumOf { it.value[0].toLong() }
            }
        }
        val start = TimeSource.Monotonic.markNow()
        while (futures.any { it.state == FutureState.SCHEDULED }) {
            assertTrue(start.elapsedNow() < 60.seconds, "${futures.count { it.state == FutureState.SCHEDULED }} threads still wait, ${computed.load()} of $values values computed")
            platform.posix.usleep(1000u)
        }
        val expected = (0 until values).sumOf { it.toLong() }
        for (f in futures) assertEquals(expected, f.result)
        assertEquals(values, computed.load())
        workers.forEach { it.requestTermination().result }
    }

    @Test
    fun aFailureIsTriedAgainAndNullIsAValue() {
        var tries = 0
        val value = sharedLazy<String?> { if (++tries == 1) error("not yet") else null }
        assertFailsWith<IllegalStateException> { value.value }
        assertFalse(value.isInitialized())
        assertEquals(null, value.value)
        assertTrue(value.isInitialized())
        assertEquals(null, value.value)
        assertEquals(2, tries)
    }
}
