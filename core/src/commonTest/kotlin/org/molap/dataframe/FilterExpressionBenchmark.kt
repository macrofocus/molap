/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.expression.VectorizedExpression
import kotlin.random.Random
import kotlin.test.Test

/**
 * Times the rows kept by predicates of the expression language ([VectorizedExpression.trueRows], as [filter] finds
 * them): a column of doubles compared to a number, to zero, to another column, ints and longs to a number, and two
 * comparisons together; and computed columns ([VectorizedExpression.column], as [add] computes them): doubles by ints,
 * by a number and by doubles, ints and longs by a number, a long divided. Runs only with MOLAP_BENCHMARK set to the number of rows (`MOLAP_BENCHMARK=1000000 ./gradlew
 * :molap:jvmTest :molap:wasmJsNodeTest --tests '*FilterExpressionBenchmark*'`); prints a Markdown table.
 */
class FilterExpressionBenchmark {
    @Test
    fun predicates() {
        val rows = benchmarkSetting("MOLAP_BENCHMARK")?.toIntOrNull() ?: return
        val df = frame(rows)
        println("| Predicate ($rows rows) | ms | rows kept |")
        println("| --- | ---: | ---: |")
        for (predicate in listOf("value > 0.5", "0.5 < value", "signed >= 0", "value > other", "qty < 50", "id >= 500000", "value > 0.5 AND qty < 50", "value > 0.5 OR qty < 50", "value > 0.5 AND qty < 50 AND id >= 500000")) {
            val expression = VectorizedExpression.of(df, predicate)
            repeat(50) { val _ = expression.trueRows() }
            var kept = 0
            val times = DoubleArray(21) {
                val start = benchmarkNanos()
                kept = expression.trueRows().size
                (benchmarkNanos() - start) / 1e6
            }
            times.sort()
            println("| $predicate | ${(times[times.size / 2] * 1000).toLong() / 1000.0} | $kept |")
        }
    }

    @Test
    fun computedColumns() {
        val rows = benchmarkSetting("MOLAP_BENCHMARK")?.toIntOrNull() ?: return
        val df = frame(rows)
        println("| Computed column ($rows rows) | ms |")
        println("| --- | ---: |")
        val expressions = listOf("value * qty", "value * 2.5", "value + other", "value * qty + other", "qty * 3", "id * 3", "id / 3")
        // every expression warmed before any is timed: the kernels they share compiled once for all
        for (expression in expressions) {
            val vectorized = VectorizedExpression.of(df, expression)
            repeat(50) { val _ = vectorized.column() }
        }
        for (expression in expressions) {
            val vectorized = VectorizedExpression.of(df, expression)
            repeat(10) { val _ = vectorized.column() }
            val times = DoubleArray(21) {
                val start = benchmarkNanos()
                val _ = vectorized.column()
                (benchmarkNanos() - start) / 1e6
            }
            times.sort()
            println("| $expression | ${(times[times.size / 2] * 1000).toLong() / 1000.0} |")
        }
    }

    private fun frame(rows: Int): DataFrame<Int, String, *> {
        val random = Random(42)
        return columnStoreOf(
            "value" to DoubleColumn(DoubleArray(rows) { random.nextDouble() }),
            "other" to DoubleColumn(DoubleArray(rows) { random.nextDouble() }),
            "signed" to DoubleColumn(DoubleArray(rows) { random.nextDouble() - 0.5 }),
            "qty" to IntColumn(IntArray(rows) { random.nextInt(100) }),
            "id" to LongColumn(LongArray(rows) { random.nextLong(1_000_000) }),
        )
    }
}
