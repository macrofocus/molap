/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.DataColumn
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.benchmarkNanos
import org.molap.dataframe.benchmarkSetting
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import kotlin.random.Random
import kotlin.test.Test

/**
 * The time of a range filter dragged along a column of a [SubsetDataFrame], in common
 * code, on each platform (JVM, Wasm on Node.js): the filtering alone, without any
 * view. [COLUMNS] columns of doubles with a range filter each, as the axes of a parallel coordinates plot, then a column
 * of categories with its categorical dimension, then a histogram of each column, then a second range filter. Runs only with MOLAP_BENCHMARK set to the number of rows
 * (`MOLAP_BENCHMARK=7000000 ./gradlew :molap:jvmTest --tests '*SubsetBenchmark*'`, `:molap:wasmJsNodeTest` for Wasm);
 * prints a Markdown table.
 */
class SubsetBenchmark {
    @Test
    fun drag() {
        val rows = benchmarkSetting("MOLAP_BENCHMARK")?.toIntOrNull() ?: return
        val random = Random(42)
        val columns: List<Pair<String, DataColumn<*>>> = List(COLUMNS) { c -> "x$c" to DoubleColumn(DoubleArray(rows) { random.nextDouble() }) } +
            ("category" to dataColumnOf(String::class, List(rows) { "cat-${random.nextInt(20)}" }))
        val frame = columnStoreOf(*columns.toTypedArray())
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val ranges = List(COLUMNS) { subset.getOrdinalDimension("x$it") }
        val brushed = ranges[0]
        val results = ArrayList<List<String>>()

        fun measure(stage: String) {
            // Warmed up by a first drag, then the drag measured: the middle half, then moves of 1 %
            var times = DoubleArray(0)
            repeat(2) {
                var from = 0.25
                brushed.filterRange(from, from + 0.5)
                times = DoubleArray(MOVES) { i ->
                    from += if (i < MOVES / 2) 0.01 else -0.01
                    val start = benchmarkNanos()
                    brushed.filterRange(from, from + 0.5)
                    (benchmarkNanos() - start) / 1e6
                }
            }
            times.sort()
            // The scan of the range filter alone
            val scans = DoubleArray(5) {
                val start = benchmarkNanos()
                (brushed as DefaultOrdinalDimension<Int, String, Any?>).updateActiveIndices()
                (benchmarkNanos() - start) / 1e6
            }.sortedArray()
            results.add(listOf(stage, subset.rowCount.toString(), fmt(times[MOVES / 2]), fmt(times.last()), fmt(scans[2])))
            brushed.filterAll()
        }

        measure("$COLUMNS range filters")
        subset.getCategoricalDimension("category")
        measure("+ categories")
        for (c in 0 until COLUMNS) subset.getDistributionDimension("x$c", FixedDistributionStrategy<Any?>(BINS, 0.0, 1.0))
        measure("+ a histogram of each column ($BINS bins)")
        ranges[1].filterRange(0.1, 0.9)
        measure("+ a second range filter")
        ranges[1].filterAll()

        println("Range filter dragged, $rows rows, $MOVES moves of 1 %")
        println("| Dimensions | Rows kept at the end | Move, median (ms) | Move, max (ms) | Scan of the range filter (ms) |")
        println("|---|---:|---:|---:|---:|")
        for (r in results) println("| ${r.joinToString(" | ")} |")
    }

    private fun fmt(ms: Double) = ((ms * 10).toLong() / 10.0).toString()

    private companion object {
        const val COLUMNS = 12
        const val BINS = 50
        const val MOVES = 20
    }
}
