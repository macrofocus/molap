/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.benchmark.db

import org.molap.csv.readCsv
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.addComputed
import org.molap.dataframe.groupBy
import org.molap.dataframe.innerJoin
import org.molap.dataframe.leftJoin
import org.molap.dataframe.rename
import org.molap.dataframe.select
import org.molap.dataframe.sum
import org.molap.dataframe.toColumnStore
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.InetAddress

/**
 * MOLAP's solution of the db-benchmark (duckdblabs/db-benchmark, benchmark/db-benchmark/README.md): the ten
 * questions of its groupby task and the five of its join task, on MOLAP's column store, each answered twice (run 1 and
 * run 2) and its time appended to a time.csv in db-benchmark's format, with the same check values (chk) as its other
 * solutions, so that one report lines them all up.
 *
 *     molap-db-benchmark <groupby|join> <data name> <data dir> <time.csv>
 *
 * e.g. `groupby G1_1e7_1e2_0_0 build/db-benchmark/repo/data build/db-benchmark/time.csv`; MACHINE_TYPE names the
 * machine in the rows (as in db-benchmark). Loading the CSV is not timed per question (as in db-benchmark); every
 * answer is a frame of its own, computed inside the timed region: the group-bys computed into their columns, the joins
 * (views) copied into a column store. Each run builds its answer from the loaded frame again: no grouping, view or
 * answer of an earlier run is reused.
 */
fun main(args: Array<String>) {
    require(args.size == 4) { "Usage: molap-db-benchmark <groupby|join> <data name> <data dir> <time.csv>" }
    val (task, dataName, dataDir, timeCsv) = args
    val bench = DbBenchmark(task, dataName, File(dataDir), File(timeCsv))
    when (task) {
        "groupby" -> bench.groupby()
        "join" -> bench.join()
        else -> error("Unknown task $task")
    }
}

/**
 * The questions of the [task] (groupby or join) on the data set [dataName], read from the CSV files of [dataDir]; the
 * times and check values are appended to [timeCsv].
 *
 * @author Luc Girardin
 */
class DbBenchmark(private val task: String, private val dataName: String, private val dataDir: File, private val timeCsv: File) {
    private val version = DbBenchmark::class.java.`package`?.implementationVersion ?: System.getProperty("molap.version") ?: "dev"
    private val git = System.getenv("MOLAP_GIT") ?: ""
    private val machineType = System.getenv("MACHINE_TYPE") ?: "local"
    private val nodename = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("")
    private var inRows = 0

    private fun read(name: String): ColumnStoreDataFrame<Int, String> {
        val file = File(dataDir, "$name.csv")
        val start = System.nanoTime()
        val df = ColumnStoreDataFrame.readCsv(file.readText())
        println("read ${file.name}: ${df.rowCount} rows, ${df.columnCount} columns in ${"%.3f".format((System.nanoTime() - start) / 1e9)} s; " +
            df.columns().joinToString { "$it: ${df.getColumnClass(it).simpleName}" })
        return df
    }

    /**
     * Answers the [question] twice by [answer] (the frame materialised inside the timing), checks it by [check] (the
     * values db-benchmark's solutions compute from their answer), and appends both runs to the time.csv.
     */
    private fun question(question: String, answer: () -> DataFrame<*, String, *>, check: (DataFrame<*, String, *>) -> List<Number>) {
        for (run in 1..2) {
            System.gc()
            val start = System.nanoTime()
            val ans = answer()
            val rows = ans.rowCount
            val cols = ans.columnCount
            val t = (System.nanoTime() - start) / 1e9
            val runtime = Runtime.getRuntime()
            val mem = (runtime.totalMemory() - runtime.freeMemory()) / 1024.0 / 1024.0 / 1024.0
            val chkStart = System.nanoTime()
            val chk = check(ans)
            val chkTime = (System.nanoTime() - chkStart) / 1e9
            log(question, rows, cols, run, t, mem, chk.joinToString(";") { str(it) }, chkTime)
            println("$question, run $run: ${"%.3f".format(t)} s, $rows rows, $cols columns, chk ${chk.joinToString(";") { str(it) }}")
        }
    }

    /** Answers the questions of the groupby task. */
    fun groupby() {
        val x = read(dataName)
        inRows = x.rowCount
        val sum = { columns: List<String> -> { ans: DataFrame<*, String, *> -> columns.map { ans.sum(it) } } }

        question("sum v1 by id1", { x.groupBy("id1").sum("v1").computed() }, sum(listOf("v1")))
        question("sum v1 by id1:id2", { x.groupBy("id1", "id2").sum("v1").computed() }, sum(listOf("v1")))
        question("sum v1 mean v3 by id3", { x.groupBy("id3").aggregate { sum("v1"); mean("v3") }.computed() }, sum(listOf("v1", "v3")))
        question("mean v1:v3 by id4", { x.groupBy("id4").mean("v1", "v2", "v3").computed() }, sum(listOf("v1", "v2", "v3")))
        question("sum v1:v3 by id6", { x.groupBy("id6").sum("v1", "v2", "v3").computed() }, sum(listOf("v1", "v2", "v3")))
        question("median v3 sd v3 by id4 id5", {
            x.groupBy("id4", "id5").aggregate { median("v3", into = "median_v3"); std("v3", into = "sd_v3") }.computed()
        }, sum(listOf("median_v3", "sd_v3")))
        question("max v1 - min v2 by id3", {
            x.groupBy("id3").aggregate { max("v1", into = "max_v1"); min("v2", into = "min_v2") }
                .addComputed("range_v1_v2") { col("max_v1") - col("min_v2") }
                .select("id3", "range_v1_v2").toColumnStore()
        }, sum(listOf("range_v1_v2")))
        question("largest two v3 by id6", {
            x.groupBy("id6").sortByDescending("v3").head(2).select("id6", "v3").rename("v3" to "largest2_v3").toColumnStore()
        }, sum(listOf("largest2_v3")))
        question("regression v1 v2 by id2 id4", {
            x.groupBy("id2", "id4").aggregate { corr("v1", "v2", into = "r") }
                .addComputed("r2") { col("r") * col("r") }
                .select("id2", "id4", "r2").toColumnStore()
        }, sum(listOf("r2")))
        question("sum v3 count by id1:id6", {
            x.groupBy("id1", "id2", "id3", "id4", "id5", "id6").aggregate { sum("v3"); count("count") }.computed()
        }, sum(listOf("v3", "count")))
    }

    /** Answers the questions of the join task. */
    fun join() {
        val x = read(dataName)
        val names = joinToTables(dataName)
        val small = read(names[0])
        val medium = read(names[1])
        val big = read(names[2])
        inRows = x.rowCount
        val chk = { ans: DataFrame<*, String, *> -> listOf<Number>(ans.sum("v1"), ans.sum("v2")) }

        question("small inner on int", { x.innerJoin(small, "id1") { "small_$it" }.toColumnStore() }, chk)
        question("medium inner on int", { x.innerJoin(medium, "id2") { "medium_$it" }.toColumnStore() }, chk)
        question("medium outer on int", { x.leftJoin(medium, "id2") { "medium_$it" }.toColumnStore() }, chk)
        question("medium inner on factor", { x.innerJoin(medium, "id5") { "medium_$it" }.toColumnStore() }, chk)
        question("big inner on int", { x.innerJoin(big, "id3") { "big_$it" }.toColumnStore() }, chk)
    }

    /** The grouped frame computed (its columns are computed when first read). */
    private fun <F : DataFrame<*, String, *>> F.computed(): F = also { it.rowCount }

    /** A check value as db-benchmark's helpers write it: a float rounded to 3 decimals, an integer as it is. */
    private fun str(value: Number): String = when (value) {
        is Double -> if (value.isNaN() || value.isInfinite()) value.toString() else BigDecimal(value).setScale(3, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString()
        else -> value.toString()
    }

    private fun log(question: String, outRows: Int, outCols: Int, run: Int, time: Double, mem: Double, chk: String, chkTime: Double) {
        val header = "nodename,batch,timestamp,task,data,in_rows,question,out_rows,out_cols,solution,version,git,fun,run,time_sec,mem_gb,cache,chk,chk_time_sec,comment,on_disk,machine_type"
        val append = timeCsv.isFile && timeCsv.length() > 0
        timeCsv.absoluteFile.parentFile.mkdirs()
        val row = listOf(
            nodename, System.getenv("BATCH") ?: "", "%.3f".format(System.currentTimeMillis() / 1000.0), task, dataName, inRows, question,
            outRows, outCols, "molap", version, git, ".groupBy", run, round3(time), round3(mem), "TRUE", chk.replace(",", "_"), round3(chkTime), "",
            "FALSE", machineType,
        ).joinToString(",")
        if (append) timeCsv.appendText(row + "\n") else timeCsv.writeText(header + "\n" + row + "\n")
    }

    private fun round3(v: Double) = BigDecimal(v).setScale(3, RoundingMode.HALF_EVEN).toPlainString()
}

/** The names of the small, medium and big tables of a join dataset (db-benchmark's join_to_tbls): J1_1e7_NA_0_0 → J1_1e7_1e1_0_0… */
fun joinToTables(dataName: String): List<String> {
    val n = dataName.split("_")[1].toDouble()
    return listOf(n / 1e6, n / 1e3, n).map { dataName.replace("NA", pretty(it)) }
}

private fun pretty(x: Double): String {
    val exponent = kotlin.math.log10(x).toInt()
    return "1e$exponent"
}
