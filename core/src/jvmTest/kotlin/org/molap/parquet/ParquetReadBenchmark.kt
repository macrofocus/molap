/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.FileSource
import org.molap.io.runNow
import org.molap.dataframe.DataFrame
import java.io.File
import kotlin.test.Test

/**
 * The speed of reading Parquet into a frame (MOLAP_BENCHMARK=parquet-read): the file of MOLAP_BENCHMARK_FILE (the
 * million rows of the Kotlin comparison, written by pyarrow: build/dataframe-benchmark-k1/dataset.parquet), as its
 * "read Parquet" reads it (DataFrame.readParquet(File), every column loaded), and each column alone; the median of 9
 * runs after 5 warm-ups.
 */
class ParquetReadBenchmark {
    private fun median(warmup: Int = 5, runs: Int = 9, block: () -> Unit): Double {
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
    fun read() {
        if (System.getenv("MOLAP_BENCHMARK") != "parquet-read") return
        val file = File(System.getenv("MOLAP_BENCHMARK_FILE") ?: error("MOLAP_BENCHMARK_FILE"))
        val frame = DataFrame.readParquet(file)
        println("READ ${frame.rowCount} rows, columns ${frame.columns().toList()}")
        // MOLAP_BENCHMARK_RUNS: more runs, for a profile (MOLAP_BENCHMARK_JFR)
        val runs = System.getenv("MOLAP_BENCHMARK_RUNS")?.toInt() ?: 9
        println(String.format("READ %-24s %8.1f ms", "all columns", median(runs = runs) { DataFrame.readParquet(file) }))
        println(String.format("READ %-24s %8.1f ms", "file bytes", median { val _ = file.readBytes() }))
        for (column in frame.columns().toList()) {
            val ms = median {
                FileSource(file).use { source ->
                    runNow { ParquetDataFrame.open(source).also { it.load(listOf(column)) } }
                }
            }
            println(String.format("READ column %-17s %8.1f ms", column, ms))
        }
    }
}
