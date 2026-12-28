/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.aggregates.aggregation.Aggregation
import org.molap.csv.toCsv
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** The value of the environment variable [name] (null where the platform has none, or in the browser). */
expect fun benchmarkSetting(name: String): String?

/** A clock in nanoseconds, for durations. */
expect fun benchmarkNanos(): Long

/**
 * Times the operations of the column store in common code, on each platform (JVM, Wasm on Node.js): the same as
 * DataFrameComparisonBenchmark measures on the JVM against Kotlin DataFrame, which has no Wasm. Runs only with
 * MOLAP_BENCHMARK set to the number of rows (`MOLAP_BENCHMARK=1000000 ./gradlew :molap:jvmTest :molap:wasmJsNodeTest
 * --tests '*ColumnStoreBenchmark*'`); prints a Markdown table.
 */
class ColumnStoreBenchmark {
    @Test
    fun operations() {
        val rows = benchmarkSetting("MOLAP_BENCHMARK")?.toIntOrNull() ?: return
        val random = Random(42)
        val categories = Array(rows) { "cat-${random.nextInt(1000)}" }
        val values = DoubleArray(rows) { random.nextDouble() }
        val quantities = IntArray(rows) { random.nextInt(100) }
        val results = ArrayList<Pair<String, Double>>()
        fun time(name: String, warmup: Int = 2, runs: Int = 5, block: () -> Any?) {
            repeat(warmup) { val _ = block() }
            val times = DoubleArray(runs) {
                val start = benchmarkNanos()
                val _ = block()
                (benchmarkNanos() - start) / 1e6
            }
            times.sort()
            results.add(name to times[runs / 2])
        }
        lateinit var cs: ColumnStoreDataFrame<Int, String>
        time("build from arrays") {
            cs = columnStoreOf(
                "id" to IntColumn(IntArray(rows) { it }),
                "category" to dataColumnOf(String::class, categories.asList()),
                "value" to DoubleColumn(values),
                "qty" to IntColumn(quantities),
            )
        }
        time("sum of a column (fresh)") { columnStoreOf("value" to DoubleColumn(values)).sum("value") }
        time("filter value > 0.5 (column)") { cs.filterDouble("value") { it > 0.5 }.rowCount }
        time("filter value > 0.5 (row)") { cs.filter { (it["value"] as Double) > 0.5 }.rowCount }
        time("sort by value") { cs.sortBy("value").getRowKey(0) }
        time("sort by category") { cs.sortBy("category").getRowKey(0) }
        time("group by category, sum value") { cs.groupBy("category").sum("value").rowCount }
        time("group by category and qty, sum") { cs.groupBy("category", "qty").sum("value").rowCount }
        time("distinct categories") { cs.distinct("category").rowCount }
        val lookup = columnStoreOf("category" to dataColumnOf(String::class, (0 until 1000).map { "cat-$it" }), "w" to DoubleColumn(DoubleArray(1000) { it / 10.0 }))
        time("inner join on category, sum") { cs.innerJoin(lookup, "category").sum("w") }
        time("add value * qty (expression), sum") { cs.addComputed("t") { col("value") * col("qty") }.sum("t") }
        time("cube: group by category, sum") {
            val view = FilterDataFrame(cs)
            @Suppress("UNCHECKED_CAST")
            view.aggregate(view.getSum("value") as Aggregation<Any?>).drillDown("category").rowCount
        }
        val csvRows = minOf(rows, 200_000)
        val head = cs.take(csvRows).toColumnStore()
        time("write CSV ($csvRows rows)") { head.toCsv().length }
        assertEquals(1000, cs.groupBy("category").sum("value").rowCount)
        println("Column store, $rows rows")
        println("| Operation | ms |")
        println("|---|---:|")
        for ((name, ms) in results) println("| $name | ${(ms * 100).toLong() / 100.0} |")
    }
}
