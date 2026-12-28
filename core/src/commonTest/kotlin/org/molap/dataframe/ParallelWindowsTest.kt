/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.dataframe

import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * The statistics of windows within groups, computed with the groups in chunks of rows (overGroups, in parallel where
 * there are threads), give what they give one group after the other: rolling windows of rows and of time, exponential
 * weights, shift and diff, on groups of every size, with nulls among the values and the times. And the times of a
 * rolling window of time give the same whether the rows come in their order (no sort) or shuffled.
 */
class ParallelWindowsTest {
    private val random = Random(23)

    @AfterTest
    fun reset() {
        ParallelGroups.forced = false
    }

    /** [n] rows of 37 groups of very different sizes, times out of order (a few null), values with nulls. */
    private fun frame(n: Int, ordered: Boolean): ColumnStoreDataFrame<Int, String> {
        val minutes = List(n) { random.nextLong(0, 5_000) }.let { if (ordered) it.sorted() else it }
        return columnStoreOf(
            "id" to dataColumnOf(Int::class, List(n) { it }),
            "g" to dataColumnOf(String::class, List(n) { "g${(random.nextDouble().let { it * it } * 37).toInt()}" }),
            "t" to dataColumnOf(Instant::class, minutes.map { if (!ordered && random.nextInt(50) == 0) null else Instant.fromEpochMilliseconds(it * 60_000) }),
            "v" to dataColumnOf(Double::class, List(n) { if (random.nextInt(20) == 0) null else random.nextDouble(-10.0, 10.0) }),
        )
    }

    private fun statistics(df: DataFrame<*, String, *>): Map<String, List<Any?>> {
        val g = df.groupBy("g")
        fun values(result: DataFrame<*, String, *>, column: String) = result.readValues(column).toList()
        return mapOf(
            "rolling mean" to values(g.rolling(5, minPeriods = 2).mean("v", into = "r"), "r"),
            "rolling max" to values(g.rolling(7).max("v", into = "r"), "r"),
            "rolling median" to values(g.rolling(4, minPeriods = 1, center = true).median("v", into = "r"), "r"),
            "rolling std" to values(g.rolling(6, minPeriods = 3).std("v", into = "r"), "r"),
            "time sum" to values(g.rolling("t", 30.minutes).sum("v", into = "r"), "r"),
            "time min" to values(g.rolling("t", 90.minutes, closed = Closed.BOTH).min("v", into = "r"), "r"),
            "time count" to values(g.rolling("t", 45.minutes).count("v", into = "r"), "r"),
            "ewm mean" to values(g.ewm(span = 5.0).mean("v", into = "r"), "r"),
            "ewm std" to values(g.ewm(alpha = 0.3, adjust = false).std("v", into = "r"), "r"),
            "diff" to values(g.diff("v", periods = 2, into = "r"), "r"),
            "shift" to values(g.shift("v", periods = -3, into = "r"), "r"),
        )
    }

    @Test
    fun chunkedAsSequential() {
        for (n in listOf(1, 2, 37, 500, 3_000)) {
            val df = frame(n, ordered = false)
            ParallelGroups.forced = false
            val sequential = statistics(df)
            ParallelGroups.forced = true
            val chunked = statistics(df)
            for ((name, expected) in sequential) assertEquals(expected, chunked[name], "$name, $n rows")
        }
    }

    /** Expressions over blocks of rows give what they give row by row, whatever the class of the columns and their nulls. */
    @Test
    fun computedAsRowByRow() {
        for (n in listOf(0, 1, 1_024, 1_025, 5_000)) for (forced in listOf(false, true)) {
            ParallelGroups.forced = forced
            val df = columnStoreOf(
                "i" to IntColumn(IntArray(n) { random.nextInt(-50, 50) }),
                "l" to LongColumn(LongArray(n) { random.nextLong(1, 1_000) }),
                "d" to DoubleColumn(DoubleArray(n) { random.nextDouble(-10.0, 10.0) }),
                "v" to dataColumnOf(Double::class, List(n) { if (it % 7 == 3) null else random.nextDouble(-10.0, 10.0) }),
            )
            fun check(name: String, frame: DataFrame<*, String, *>, expected: (i: Double, l: Double, d: Double, v: Double?) -> Double?) {
                val i = df.readValues("i"); val l = df.readValues("l"); val d = df.readValues("d"); val v = df.readValues("v")
                val rows = List(n) { r -> expected((i[r] as Int).toDouble(), (l[r] as Long).toDouble(), d[r] as Double, v[r] as Double?) }
                assertEquals(rows, frame.readValues("c").toList(), "$name, $n rows, forced $forced")
            }
            check("i * d", df.addComputed("c") { col("i") * col("d") }) { i, _, d, _ -> i * d }
            check("(d - i) * (d + l) / l", df.addComputed("c") { (col("d") - col("i")) * (col("d") + col("l")) / col("l") }) { i, l, d, _ -> (d - i) * (d + l) / l }
            check("v + 1", df.addComputed("c") { col("v") + 1.0 }) { _, _, _, v -> v?.let { it + 1.0 } }
            check("2 / l % 3", df.addComputed("c") { 2.0 / col("l") % 3.0 }) { _, l, _, _ -> 2.0 / l % 3.0 }
            check("max(abs(d), i)", df.addComputed("c") { max(abs(col("d")), col("i")) }) { i, _, d, _ -> maxOf(kotlin.math.abs(d), i) }
            check("i", df.addComputed("c") { col("i") }) { i, _, _, _ -> i }
            check("d", df.addComputed("c") { col("d") }) { _, _, d, _ -> d }
            check("1.5", df.addComputed("c") { lit(1.5) }) { _, _, _, _ -> 1.5 }
        }
    }

    /** Joins as of the last quote, quotes in their order (counted in chunks) or not, give what they give in one chunk. */
    @Test
    fun asofInChunksAsSequential() {
        for (n in listOf(1, 40, 3_000)) for (ordered in listOf(true, false)) {
            val quotes = frame(n / 3 + 1, ordered).rename("id" to "quote", "v" to "bid")
            val trades = frame(n, ordered = true)
            for (direction in AsofDirection.entries) {
                fun joined(): List<Any?> = trades.mergeAsof(quotes, "t", "g", direction = direction).let { r -> r.columns().flatMap { r.readValues(it).toList() } }
                ParallelGroups.forced = false
                val sequential = joined()
                ParallelGroups.forced = true
                assertEquals(sequential, joined(), "$n rows, ordered $ordered, $direction")
            }
        }
    }

    @Test
    fun timesInOrderAsShuffled() {
        for (forced in listOf(false, true)) {
            ParallelGroups.forced = forced
            val ordered = frame(2_000, ordered = true)
            // the same rows in another order: the results of each row (by its id) the same
            val shuffled = ordered.filterRows { IntArray(it.rowCount) { i -> i }.also { a -> a.shuffle(random) } }
            for ((frame, other) in listOf(ordered to shuffled)) {
                fun byId(df: DataFrame<*, String, *>): Map<Any?, Any?> {
                    val r = df.groupBy("g").rolling("t", 40.minutes).mean("v", into = "r")
                    return r.readValues("id").toList().zip(r.readValues("r").toList()).toMap()
                }
                val a = byId(frame)
                val b = byId(other)
                for ((id, value) in a) {
                    val w = b[id]
                    if (value is Double && w is Double) assertEquals(value, w, 1e-9, "row $id, forced $forced") else assertEquals(value, w, "row $id, forced $forced")
                }
            }
        }
    }
}
