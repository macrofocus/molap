/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.benchmark.dataframe

import org.molap.io.ByteArraySink
import org.molap.parquet.Codec
import org.molap.parquet.ParquetOptions
import org.molap.parquet.writeParquet
import org.molap.csv.readCsv
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.addComputed
import org.molap.csv.toCsv
import org.molap.dataframe.gather
import org.molap.dataframe.pivotCounts
import org.molap.dataframe.ColumnKey
import org.molap.dataframe.get
import org.molap.dataframe.groupBy
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.concat
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.describe
import org.molap.dataframe.filterDouble
import org.molap.dataframe.innerJoin
import org.molap.dataframe.joinWhere
import org.molap.dataframe.max
import org.molap.dataframe.mean
import org.molap.dataframe.median
import org.molap.dataframe.min
import org.molap.dataframe.parse
import org.molap.dataframe.std
import org.molap.dataframe.sum
import org.molap.dataframe.take
import org.molap.dataframe.toColumnStore
import kotlin.random.Random
import kotlin.test.Test

/**
 * The operations of [DataFrameComparisonBenchmark] on which MOLAP was slower than another library, MOLAP alone: each
 * timed for HOTSPOT_SECONDS (2 by default) after as long a warm-up, the median printed. HOTSPOT_ONLY (a substring of
 * the names, comma-separated) picks some, to profile them (JFR) one at a time. Run only with HOTSPOT_BENCHMARK=1.
 */
class HotspotBenchmark {
    private val rows = System.getenv("DATAFRAME_BENCHMARK_ROWS")?.toInt() ?: 1_000_000
    private val seconds = System.getenv("HOTSPOT_SECONDS")?.toDouble() ?: 2.0
    private val only = System.getenv("HOTSPOT_ONLY")?.split(',')?.filter { it.isNotBlank() }

    private fun time(name: String, block: () -> Any?) {
        if (only != null && only.none { name.contains(it) }) return
        System.gc()
        val until = System.nanoTime() + (seconds * 1e9).toLong()
        while (System.nanoTime() < until) { val _ = block() }
        val times = ArrayList<Double>()
        val end = System.nanoTime() + (seconds * 1e9).toLong()
        while (System.nanoTime() < end || times.size < 5) {
            val start = System.nanoTime()
            val _ = block()
            times.add((System.nanoTime() - start) / 1e6)
        }
        times.sort()
        println(String.format("HOTSPOT %-48s %9.3f ms  (min %.3f, %d runs)", name, times[times.size / 2], times[0], times.size))
    }

    @Test
    fun hotspots() {
        if (System.getenv("HOTSPOT_BENCHMARK") != "1") return
        val random = Random(42)
        val ids = IntArray(rows) { it }
        val cats = List(rows) { "cat-${random.nextInt(1000)}" }
        val values = DoubleArray(rows) { random.nextDouble() }
        val qty = IntArray(rows) { random.nextInt(100) }
        val cs = columnStoreOf(
            "id" to IntColumn(ids),
            "category" to dataColumnOf(String::class, cats),
            "value" to DoubleColumn(values),
            "qty" to IntColumn(qty),
        )
        fun freshStore() = columnStoreOf("value" to DoubleColumn(values))

        time("sum of a column") { freshStore().sum("value") }
        time("mean, min and max of a column") { freshStore().let { it.mean("value") + it.min("value")!! + it.max("value")!! } }
        time("median of a column") { freshStore().median("value") }
        time("standard deviation of a column") { freshStore().std("value") }
        time("describe") { cs.describe().rowCount }
        time("filter (column predicate), then copy") { cs.filterDouble("value") { it > 0.5 }.toColumnStore().rowCount }
        time("add value * qty (column expression), sum it") { cs.addComputed("total") { col("value") * col("qty") }.sum("total") }
        time("concat with itself, then copy") { cs.concat(cs).toColumnStore().rowCount }

        time("pivot counts category × qty") { cs.groupBy("category").pivotCounts("qty").rowCount }
        time("gather value and qty into rows") { cs.gather("value", "qty", key = "key", value = "v").rowCount }
        time("group by category: std value") { cs.groupBy("category").std("value").rowCount }
        val valueKey = ColumnKey.of<String, Double>("value")
        time("read every cell of a column (by key)") { val c = cs[valueKey]; var sum = 0.0; for (r in 0 until rows) sum += c.at(r); sum }

        val few = rows / 100
        val fewStore = cs.take(few).toColumnStore()
        val bands = columnStoreOf("lo" to DoubleColumn(DoubleArray(100) { it / 100.0 }), "hi" to DoubleColumn(DoubleArray(100) { (it + 1) / 100.0 }), "band" to IntColumn(IntArray(100) { it }))
        time("join with a condition") { fewStore.joinWhere(bands) { "value" ge "lo"; "value" lt "hi" }.rowCount }

        val textRows = minOf(rows, 200_000)
        val texts = (0 until textRows).map { values[it].toString() }
        val textsStore = columnStoreOf("value" to dataColumnOf(String::class, texts))
        time("parse decimals from strings") { textsStore.parse().getColumnClass("value") }

        val csv = buildString {
            append("id,category,value,qty\n")
            for (i in 0 until textRows) append(ids[i]).append(',').append(cats[i]).append(',').append(values[i]).append(',').append(qty[i]).append('\n')
        }
        time("parse CSV") { ColumnStoreDataFrame.readCsv(csv).rowCount }

        val csvStore = ColumnStoreDataFrame.readCsv(csv)
        time("write CSV") { csvStore.toCsv().length }

        val snappy = ParquetOptions(codec = Codec.SNAPPY)
        time("write Parquet") { ByteArraySink().also { cs.writeParquet(it, snappy) }.toByteArray().size }

        val r7 = Random(7)
        val users = List(rows) { "user-${r7.nextInt(rows / 2)}" }
        val wide = columnStoreOf("user" to dataColumnOf(String::class, users), "value" to DoubleColumn(values))
        val someUsers = (0 until rows / 10).map { "user-$it" }
        val lookupUsers = columnStoreOf("user" to dataColumnOf(String::class, someUsers), "w" to DoubleColumn(DoubleArray(someUsers.size) { 1.0 }))
        time("many keys: inner join on user") { wide.innerJoin(lookupUsers, "user").sum("w") }
    }
}
