/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * A loop run in blocks ([inBlocks]) while its code is not compiled yet, by one thread at a time, then by all: every row
 * once, whatever the number of rows and of chunks; and a block that throws leaves the others free to go on.
 */
class WarmUpTest {
    @Test
    fun everyRowOnce() {
        for (n in listOf(0, 1, 127, 1024, 5_000, 3_000_000)) for (chunks in listOf(1, 7, 64)) {
            val seen = ByteArray(n)
            overRows(n, chunks) { from, to -> for (i in from until to) seen[i]++ }
            assertTrue(seen.all { it == 1.toByte() }, "$n rows in $chunks chunks")
        }
    }

    @Test
    fun oneThreadAtATimeUntilCompiled() {
        // long calls: not compiled for the time limit, after which every thread runs them
        val inside = AtomicInteger()
        val most = AtomicInteger()
        val rows = AtomicIntegerArray(400)
        overRows(400, 40) { from, to ->
            most.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
            for (i in from until to) { rows.incrementAndGet(i); Thread.sleep(0, 500_000) }
            inside.decrementAndGet()
        }
        for (i in 0 until 400) assertEquals(1, rows[i])
        if (parallelProcessors > 2) assertTrue(most.get() > 1, "one thread to the end")
    }

    /**
     * Rows of 2 us on one thread, of 20 to 65 us on several at once for the first 40,000 such: taken for compiled, found slow
     * (after a block and a quarter of one, on 16 threads 20,000 rows), then warmed up
     * again, the slower threads still in their blocks.
     */
    @Test
    fun slowOnManyThreads() {
        val n = 120_000
        val chunks = 16
        val inside = AtomicInteger()
        val slow = AtomicInteger()
        val rows = AtomicIntegerArray(n)
        val last = IntArray(chunks) { (it.toLong() * n / chunks).toInt() }
        val inOrder = AtomicInteger()
        overRows(n, chunks) { from, to ->
            inside.incrementAndGet()
            val chunk = ((from.toLong() * chunks + chunks - 1) / n).toInt().coerceAtMost(chunks - 1)
            if (last[chunk] == from) inOrder.addAndGet(to - from)
            last[chunk] = to
            for (i in from until to) {
                rows.incrementAndGet(i)
                val time = if (inside.get() > 1 && slow.get() < 40_000) { slow.incrementAndGet(); 20_000L + 3_000L * chunk } else 2_000L
                val start = System.nanoTime()
                while (System.nanoTime() - start < time) Thread.onSpinWait()
            }
            inside.decrementAndGet()
        }
        for (i in 0 until n) assertEquals(1, rows[i], "row $i")
        assertEquals(n, inOrder.get(), "rows in the order of their chunk")
        if (parallelProcessors > 2) assertTrue(slow.get() > 0, "never on several threads")
    }

    @Test
    fun aBlockThatThrows() {
        fun run(fail: Boolean): Int {
            val count = AtomicInteger()
            overRows(10_000, 8) { from, to -> if (fail) throw IllegalStateException("no") else count.addAndGet(to - from) }
            return count.get()
        }
        assertFailsWith<Throwable> { run(true) }
        assertEquals(10_000, run(false))
    }
}
