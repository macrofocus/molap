/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteArraySink
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import kotlin.random.Random
import kotlin.test.Test

/**
 * The speed of writing a column store as Parquet (MOLAP_BENCHMARK=parquet-write): the million rows of the Kotlin
 * comparison (benchmark, DataFrameComparisonBenchmark: id, category of 1,000 strings, value, qty), as its
 * "write Parquet" writes them (Snappy, in memory), and with the other codecs; the median of 7 runs after 5 warm-ups.
 */
class ColumnStoreWriteBenchmark {
    private fun median(warmup: Int = 5, runs: Int = 7, block: () -> Unit): Double {
        repeat(warmup) { block() }
        val times = DoubleArray(runs) {
            val start = System.nanoTime()
            block()
            (System.nanoTime() - start) / 1e6
        }
        times.sort()
        return times[runs / 2]
    }

    @Test
    fun write() {
        if (System.getenv("MOLAP_BENCHMARK") != "parquet-write") return
        val rows = 1_000_000
        val random = Random(42)
        val ids = IntArray(rows) { it }
        val categories = List(rows) { "cat-${random.nextInt(1000)}" }
        val values = DoubleArray(rows)
        val qtys = IntArray(rows)
        for (i in 0 until rows) { values[i] = random.nextDouble(); qtys[i] = random.nextInt(100) }
        val frame = columnStoreOf(
            "id" to IntColumn(ids),
            "category" to dataColumnOf(String::class, categories),
            "value" to DoubleColumn(values),
            "qty" to IntColumn(qtys),
        )
        for ((name, options) in listOf(
            "Snappy" to ParquetOptions(codec = Codec.SNAPPY),
            "uncompressed" to ParquetOptions(codec = Codec.UNCOMPRESSED),
            "Snappy, no dictionary" to ParquetOptions(codec = Codec.SNAPPY, dictionary = false),
        )) {
            var size = 0
            val ms = median { size = ByteArraySink().also { frame.writeParquet(it, options) }.toByteArray().size }
            println(String.format("WRITE %-24s %8.1f ms  %6.1f MB", name, ms, size / 1e6))
        }
        for ((name, frame1) in listOf(
            "id" to columnStoreOf("id" to IntColumn(ids)),
            "category" to columnStoreOf("category" to dataColumnOf(String::class, categories)),
            "value" to columnStoreOf("value" to DoubleColumn(values)),
            "qty" to columnStoreOf("qty" to IntColumn(qtys)),
        )) {
            val ms = median { ByteArraySink().also { frame1.writeParquet(it, ParquetOptions(codec = Codec.SNAPPY)) } }
            println(String.format("WRITE column %-17s %8.1f ms", name, ms))
        }
    }
}
