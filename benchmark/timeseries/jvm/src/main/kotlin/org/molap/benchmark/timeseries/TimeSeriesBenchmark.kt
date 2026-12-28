/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.benchmark.timeseries

import org.molap.csv.readCsv
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.Frequency
import org.molap.dataframe.columnSlice
import org.molap.dataframe.convert
import org.molap.dataframe.groupBy
import org.molap.dataframe.mergeAsof
import org.molap.dataframe.readValues
import org.molap.dataframe.rolling
import org.molap.dataframe.sum
import org.molap.dataframe.toColumnStore
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.InetAddress
import kotlin.time.Duration.Companion.hours
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * MOLAP's solution of the time-series benchmark (benchmark/timeseries/README.md): its six questions on MOLAP's
 * column store, each answered twice (run 1 and run 2) and its time and check values appended to a time.csv in
 * db-benchmark's format, as the pandas, Polars, DuckDB and data.table solutions do.
 *
 *     molap-timeseries-benchmark <data name> <data dir> <time.csv>
 *
 * e.g. `T1_1e7 build/timeseries-benchmark/data build/timeseries-benchmark/time.csv`. Loading the CSV and turning the
 * times (milliseconds) into Instants is not timed. Every answer is computed inside the timing: the column a window
 * statistic adds computed (it is computed when first read), the bins aggregated, the as-of join (a view) copied into a
 * column store. Each run builds its answer from the loaded frame again.
 */
fun main(args: Array<String>) {
    require(args.size == 3) { "Usage: molap-timeseries-benchmark <data name> <data dir> <time.csv>" }
    TimeSeriesBenchmark(args[0], File(args[1]), File(args[2])).run()
}

/**
 * The questions of the time-series benchmark on the data set [dataName], read from the CSV files of [dataDir]; the
 * times and check values are appended to [timeCsv].
 *
 * @author Luc Girardin
 */
class TimeSeriesBenchmark(private val dataName: String, private val dataDir: File, private val timeCsv: File) {
    private val version = TimeSeriesBenchmark::class.java.`package`?.implementationVersion ?: System.getProperty("molap.version") ?: "dev"
    private val git = System.getenv("MOLAP_GIT") ?: ""
    private val machineType = System.getenv("MACHINE_TYPE") ?: "local"
    private val nodename = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("")
    private var inRows = 0

    private fun read(name: String): DataFrame<Int, String, *> {
        val file = File(dataDir, "${dataName}_$name.csv")
        val start = System.nanoTime()
        val df = ColumnStoreDataFrame.readCsv(file.readText())
            .convert("time").with(Instant::class) { Instant.fromEpochMilliseconds((it as Number).toLong()) }
            .toColumnStore()
        println("read ${file.name}: ${df.rowCount} rows, ${df.columnCount} columns in ${"%.3f".format((System.nanoTime() - start) / 1e9)} s; " +
            df.columns().joinToString { "$it: ${df.getColumnClass(it).simpleName}" })
        return df
    }

    private fun question(question: String, answer: () -> DataFrame<*, String, *>, check: (DataFrame<*, String, *>) -> List<Number>) {
        for (run in 1..2) {
            System.gc()
            val start = System.nanoTime()
            val ans = answer()
            val t = (System.nanoTime() - start) / 1e9
            val runtime = Runtime.getRuntime()
            val mem = (runtime.totalMemory() - runtime.freeMemory()) / 1024.0 / 1024.0 / 1024.0
            val chkStart = System.nanoTime()
            val chk = check(ans).joinToString(";") { str(it) }
            val chkTime = (System.nanoTime() - chkStart) / 1e9
            log(question, ans.rowCount, ans.columnCount, run, t, mem, chk, chkTime)
            println("$question, run $run: ${"%.3f".format(t)} s, ${ans.rowCount} rows, chk $chk")
        }
    }

    /** Answers the questions, each twice. */
    fun run() {
        val x = read("ticks")
        val q = read("quotes")
        inRows = x.rowCount
        val sumCount = { column: String -> { ans: DataFrame<*, String, *> -> listOf<Number>(ans.sum(column), present(ans, column)) } }

        question("diff price by id", { x.groupBy("id").diff("price", into = "d").computed("d") }, sumCount("d"))
        question("rolling mean 100 rows by id", { x.groupBy("id").rolling(100).mean("price", into = "r").computed("r") }, sumCount("r"))
        question("rolling sum 1 hour by id", { x.groupBy("id").rolling("time", 1.hours).sum("qty", into = "s").computed("s") }, sumCount("s"))
        question("ewm mean span 20 by id", { x.groupBy("id").ewm(span = 20.0).mean("price", into = "e").computed("e") }, sumCount("e"))
        val ohlcv = listOf("open", "high", "low", "close", "volume")
        question("resample 1 hour ohlcv by id", {
            x.groupBy("id").resample("time", Frequency.hours(1), fillEmpty = false).aggregate {
                first("price", into = "open"); max("price", into = "high"); min("price", into = "low"); last("price", into = "close")
                sum("qty", into = "volume")
            }.computed(*ohlcv.toTypedArray())
        }, { ans -> ohlcv.map { ans.sum(it) } })
        question("asof join quotes by id", { x.mergeAsof(q, "time", "id").toColumnStore() }, sumCount("bid"))
    }

    /** The data frame with the [columns] computed (a computed column is computed when first read). */
    private fun <F : DataFrame<*, String, *>> F.computed(vararg columns: String): F = also { df -> df.rowCount; columns.forEach { df.columnSlice(it) } }

    /** The rows of the [column] with a number (not null, not NaN). */
    private fun present(df: DataFrame<*, String, *>, column: String): Int =
        df.readValues(column).count { it != null && !(it is Double && it.isNaN()) }

    /** A check value as db-benchmark's helpers write it: a float rounded to 3 decimals, an integer as it is. */
    private fun str(value: Number): String = when (value) {
        is Double -> when {
            value.isNaN() || value.isInfinite() -> value.toString()
            value == Math.rint(value) && kotlin.math.abs(value) < 9.0e15 -> value.toLong().toString()
            else -> BigDecimal(value).setScale(3, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString()
        }
        else -> value.toString()
    }

    private fun log(question: String, outRows: Int, outCols: Int, run: Int, time: Double, mem: Double, chk: String, chkTime: Double) {
        val header = "nodename,batch,timestamp,task,data,in_rows,question,out_rows,out_cols,solution,version,git,fun,run,time_sec,mem_gb,cache,chk,chk_time_sec,comment,on_disk,machine_type"
        val append = timeCsv.isFile && timeCsv.length() > 0
        timeCsv.absoluteFile.parentFile.mkdirs()
        val row = listOf(
            nodename, System.getenv("BATCH") ?: "", "%.3f".format(System.currentTimeMillis() / 1000.0), "timeseries", dataName, inRows, question,
            outRows, outCols, "molap", version, git, ".groupBy", run, round3(time), round3(mem), "TRUE", chk, round3(chkTime), "",
            "FALSE", machineType,
        ).joinToString(",")
        if (append) timeCsv.appendText(row + "\n") else timeCsv.writeText(header + "\n" + row + "\n")
    }

    private fun round3(v: Double) = BigDecimal(v).setScale(3, RoundingMode.HALF_EVEN).toPlainString()
}
