/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.random.Random
import kotlin.test.Test

/**
 * Times reductions and a group-by with MOLAP's chunked kernels at different sizes of chunk, and without them (one
 * thread), alternated in the same process, to see from how much work a chunk pays for its thread. Runs only with
 * MOLAP_BENCHMARK set to the number of rows (`MOLAP_BENCHMARK=1000000 ./gradlew :molap:jvmTest --tests
 * '*ChunkingBenchmark*'`); prints a Markdown table.
 */
class ChunkingBenchmark {
    @Test
    fun chunking() {
        val rows = benchmarkSetting("MOLAP_BENCHMARK")?.toIntOrNull() ?: return
        val random = Random(42)
        val values = DoubleArray(rows) { random.nextDouble() * 100 }
        val ints = IntArray(rows) { random.nextInt(-1000, 1000) }
        val nulls = NullMask.of(rows) { random.nextInt(10) == 0 }
        val keys = IntArray(rows) { random.nextInt(1000) }
        val operations = listOf<Pair<String, () -> Any?>>(
            "sum, doubles" to { columnStoreOf("v" to DoubleColumn(values)).sum("v") },
            "min, doubles with nulls" to { columnStoreOf("v" to DoubleColumn(values, nulls)).min("v") },
            "sum, ints" to { columnStoreOf("v" to IntColumn(ints)).sum("v") },
            "group by 1000 keys, sum" to { columnStoreOf("k" to IntColumn(keys), "v" to DoubleColumn(values)).groupBy("k").aggregate { sum("v") }.rowCount },
        )
        val defaultMinimum = ParallelGroups.minimumRows
        val defaultPerChunk = ParallelGroups.rowsPerChunk
        // (name, minimumRows, rowsPerChunk)
        val settings = listOf(
            Triple("one thread", Int.MAX_VALUE, defaultPerChunk),
            Triple("chunks of 64 Ki (now)", defaultMinimum, defaultPerChunk),
            Triple("chunks of 256 Ki", defaultMinimum, 1 shl 18),
            Triple("chunks of 1 Mi", defaultMinimum, 1 shl 20),
        )
        val times = Array(operations.size) { Array(settings.size) { DoubleArray(21) } }
        try {
            for ((o, operation) in operations.withIndex()) {
                for ((s, setting) in settings.withIndex()) {
                    ParallelGroups.minimumRows = setting.second
                    ParallelGroups.rowsPerChunk = setting.third
                    repeat(100) { val _ = operation.second() }
                }
                for (run in 0 until 21) {
                    for ((s, setting) in settings.withIndex()) {
                        ParallelGroups.minimumRows = setting.second
                        ParallelGroups.rowsPerChunk = setting.third
                        val start = benchmarkNanos()
                        val _ = operation.second()
                        times[o][s][run] = (benchmarkNanos() - start) / 1e6
                    }
                }
            }
        } finally {
            ParallelGroups.minimumRows = defaultMinimum
            ParallelGroups.rowsPerChunk = defaultPerChunk
        }
        println("| Operation ($rows rows), median ms | " + settings.joinToString(" | ") { it.first } + " |")
        println("| --- |" + settings.joinToString("") { " ---: |" })
        for ((o, operation) in operations.withIndex()) {
            println("| ${operation.first} | " + times[o].joinToString(" | ") { val t = it.sortedArray(); "${(t[t.size / 2] * 1000).toLong() / 1000.0}" } + " |")
        }
    }
}
