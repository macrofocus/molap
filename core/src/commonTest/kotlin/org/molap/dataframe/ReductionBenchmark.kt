/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.random.Random
import kotlin.test.Test

/**
 * Times the reductions of a column (sum, mean, min, max, standard deviation, the finite range of [columnStatistics]) on
 * the columns they meet: doubles without nulls, with nulls, a filtered view of them, ints and longs. Each on a column
 * made again (or a view of one, whose statistics are not kept), so that the statistics kept with a column are not read
 * instead. Runs only with MOLAP_BENCHMARK set to the number of rows (`MOLAP_BENCHMARK=1000000 ./gradlew :molap:jvmTest
 * :molap:wasmJsNodeTest --tests '*ReductionBenchmark*'`); prints a Markdown table.
 */
class ReductionBenchmark {
    @Test
    fun reductions() {
        val rows = benchmarkSetting("MOLAP_BENCHMARK")?.toIntOrNull() ?: return
        val random = Random(42)
        val values = DoubleArray(rows) { random.nextDouble() * 100 }
        val nulls = NullMask.of(rows) { random.nextInt(10) == 0 }
        val ints = IntArray(rows) { random.nextInt(-1000, 1000) }
        val longs = LongArray(rows) { random.nextLong(-1_000_000, 1_000_000) }
        val keep = DoubleArray(rows) { random.nextDouble() }
        val results = ArrayList<Pair<String, Double>>()
        fun time(name: String, block: () -> Any?) {
            // enough for the JIT to compile again a kernel that meets a new kind of column
            repeat(200) { val _ = block() }
            val times = DoubleArray(21) {
                val start = benchmarkNanos()
                val _ = block()
                (benchmarkNanos() - start) / 1e6
            }
            times.sort()
            results.add(name to times[times.size / 2])
        }
        // the filter made once: its rows are kept by the view
        val filtered = columnStoreOf("v" to DoubleColumn(values), "k" to DoubleColumn(keep)).filterDouble("k") { it > 0.5 }
        val frames = listOf<Pair<String, () -> DataFrame<*, String, *>>>(
            "doubles" to { columnStoreOf("v" to DoubleColumn(values)) },
            "doubles with nulls" to { columnStoreOf("v" to DoubleColumn(values, nulls)) },
            "doubles, filtered" to { filtered },
            "ints" to { columnStoreOf("v" to IntColumn(ints)) },
            "longs" to { columnStoreOf("v" to LongColumn(longs)) },
        )
        for ((kind, make) in frames) {
            time("sum, $kind") { make().sum("v") }
            time("mean, $kind") { make().mean("v") }
            time("min, $kind") { make().min("v") }
            time("std, $kind") { make().std("v") }
            time("columnStatistics, $kind") { make().columnStatistics("v").sum }
        }
        println("| Reduction ($rows rows) | ms |")
        println("| --- | ---: |")
        for ((name, ms) in results) println("| $name | ${(ms * 1000).toLong() / 1000.0} |")
    }
}
