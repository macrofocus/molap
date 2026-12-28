/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.random.Random
import kotlin.test.Test

/**
 * Times the db-benchmark's group-by on all six keys (q10, `sum v3 count by id1:id6`) and its parts, on data shaped as
 * its G1_1e7_1e2_0_0 (id1, id2, id3 strings of 100, 100 and rows / 100 values, id4, id5, id6 integers of 100, 100 and
 * rows / 100 values, v3 decimals), warm. Runs only with MOLAP_BENCHMARK set to the number of rows
 * (`MOLAP_BENCHMARK=10000000 ./gradlew :molap:jvmTest --tests '*ManyKeysBenchmark*'`); prints the medians.
 */
class ManyKeysBenchmark {
    @Test
    fun manyKeys() {
        val rows = benchmarkSetting("MOLAP_BENCHMARK")?.toIntOrNull() ?: return
        val random = Random(108)
        val large = maxOf(1, rows / 100)
        fun strings(distinct: Int) = DictionaryColumn(IntArray(rows) { random.nextInt(distinct) }, List(distinct) { "id$it" }, String::class)
        val df = columnStoreOf(
            "id1" to strings(100), "id2" to strings(100), "id3" to strings(large),
            "id4" to IntColumn(IntArray(rows) { random.nextInt(1, 101) }),
            "id5" to IntColumn(IntArray(rows) { random.nextInt(1, 101) }),
            "id6" to IntColumn(IntArray(rows) { random.nextInt(1, large + 1) }),
            "v3" to DoubleColumn(DoubleArray(rows) { (random.nextDouble() * 100 * 1e6).toLong() / 1e6 }),
        )
        val keys = listOf("id1", "id2", "id3", "id4", "id5", "id6")
        // the first calls, as the db-benchmark's run 1 and run 2 see them (here without the questions before)
        val cold = DoubleArray(3) {
            val start = benchmarkNanos()
            val _ = df.groupBy(*keys.toTypedArray()).aggregate { sum("v3"); count("count") }.rowCount
            ((benchmarkNanos() - start) / 1e6)
        }
        println("q10 first calls: " + cold.joinToString { "${(it * 10).toLong() / 10.0} ms" })
        val groups = df.groups(keys)
        println("$rows rows, ${groups.count} groups")
        val sum = GroupAggregation("v3", "v3", GroupAggregation.Kind.SUM)
        val count = GroupAggregation<String>("count", null, GroupAggregation.Kind.COUNT)
        val operations = listOf<Pair<String, () -> Any?>>(
            "q10 (groups, keys, sum, count)" to { df.groupBy(*keys.toTypedArray()).aggregate { sum("v3"); count("count") }.rowCount },
            "groups" to { df.groups(keys).count },
            "sum v3 (groups given)" to { aggregate(df, groups, sum) },
            "count (groups given)" to { aggregate(df, groups, count) },
            "keys (groups given)" to { df.groupBy(*keys.toTypedArray()).keys().rowCount },
        )
        val runs = 11
        val times = Array(operations.size) { DoubleArray(runs) }
        for ((o, operation) in operations.withIndex()) repeat(5) { val _ = operation.second() }
        for (run in 0 until runs) {
            for ((o, operation) in operations.withIndex()) {
                val start = benchmarkNanos()
                val _ = operation.second()
                times[o][run] = (benchmarkNanos() - start) / 1e6
            }
        }
        for ((o, operation) in operations.withIndex()) {
            val t = times[o].sortedArray()
            println("${operation.first}: median ${(t[t.size / 2] * 10).toLong() / 10.0} ms (min ${(t[0] * 10).toLong() / 10.0})")
        }
    }
}
