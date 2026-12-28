/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.random.Random
import kotlin.test.Test

/**
 * Times describe() (as Kotlin DataFrame's: the distinct values of every column) against describe(distinctNumbers =
 * false) (as pandas': none for the numbers, their quartiles selected) on a frame like the data set of the comparison
 * with Kotlin DataFrame, pandas and Polars (id, category, value, qty), the two alternated so that both meet the same
 * state of the machine. Runs only with MOLAP_BENCHMARK set to the number of rows (`MOLAP_BENCHMARK=1000000 ./gradlew
 * :molap:jvmTest :molap:wasmJsNodeTest --tests '*DescribeBenchmark*'`); prints a Markdown table.
 */
class DescribeBenchmark {
    @Test
    fun describe() {
        val rows = benchmarkSetting("MOLAP_BENCHMARK")?.toIntOrNull() ?: return
        val random = Random(42)
        val categories = Array(1000) { "cat-$it" }
        val frame = columnStoreOf(
            "id" to IntColumn(IntArray(rows) { it }),
            "category" to DataColumnBuilder(String::class, rows).apply { repeat(rows) { add(categories[random.nextInt(categories.size)]) } }.build(),
            "value" to DoubleColumn(DoubleArray(rows) { random.nextDouble() }),
            "qty" to IntColumn(IntArray(rows) { random.nextInt(1, 51) }),
        )
        val variants = listOf<Pair<String, () -> Any>>(
            "describe()" to { frame.describe().rowCount },
            "describe(distinctNumbers = false)" to { frame.describe(distinctNumbers = false).rowCount },
        )
        repeat(5) { for ((_, block) in variants) { val _ = block() } }
        val times = Array(variants.size) { DoubleArray(15) }
        for (run in 0 until 15) {
            for ((v, variant) in variants.withIndex()) {
                val start = benchmarkNanos()
                val _ = variant.second()
                times[v][run] = (benchmarkNanos() - start) / 1e6
            }
        }
        println("| describe ($rows rows) | median ms | min ms |")
        println("| --- | ---: | ---: |")
        for ((v, variant) in variants.withIndex()) {
            val sorted = times[v].sortedArray()
            println("| ${variant.first} | ${(sorted[sorted.size / 2] * 100).toLong() / 100.0} | ${(sorted[0] * 100).toLong() / 100.0} |")
        }
    }
}
