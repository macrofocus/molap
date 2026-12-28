/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.benchmark.dataframe

import org.jetbrains.kotlinx.dataframe.DataColumn
import org.jetbrains.kotlinx.dataframe.api.dataFrameOf
import org.jetbrains.kotlinx.dataframe.io.readCsvStr
import org.junit.Assume.assumeTrue
import org.molap.csv.readCsv
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import java.io.File
import java.util.Locale
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.kotlinx.dataframe.DataFrame as KDataFrame

/**
 * The memory a frame takes in MOLAP's column store and in Kotlin DataFrame, over the rows of [DataFrameComparisonBenchmark]
 * (id: Int, category: String of 1,000 values, value: Double, qty: Int): built from columns, the strings of a category
 * shared, and read from CSV, as each library reads it. A million rows (MEMORY_ROWS for another number).
 *
 * Each frame is alone in a JVM of its own ([main]), which holds several of them and nothing they are made from: the heap
 * in use after a full collection, less that with the first ones alone, by the number of those added. The serial collector: G1 rounds large arrays
 * up to its regions.
 *
 *     MEMORY_BENCHMARK=1 ./gradlew :molap-benchmark-kotlin-dataframe:test --tests '*MemoryBenchmark*' --rerun
 *
 * With pandas, Polars and DuckDB: benchmark/memory/run.sh.
 *
 * @author Luc Girardin
 */
class MemoryBenchmark {
    @Test
    fun retainedHeap() {
        assumeTrue("Run with MEMORY_BENCHMARK=1", System.getenv("MEMORY_BENCHMARK") == "1")
        val rows = System.getenv("MEMORY_ROWS")?.toInt() ?: 1_000_000
        val table = StringBuilder("library,way,options,bytes\n")
        println("$rows rows, JVM ${System.getProperty("java.version")}, MB of 1,048,576 bytes")
        for (options in listOf(emptyList(), listOf("-XX:+UseCompactObjectHeaders"))) for (way in listOf("columns", "csv")) {
            val (molap, kotlin) = listOf("molap", "kotlin").map { measure(it, way, rows, options) }
            assertEquals(molap.second, kotlin.second, 1e-6 * rows, "The same values")
            for ((library, bytes) in listOf("molap" to molap.first, "kotlin-dataframe" to kotlin.first)) table.append("$library,$way,${options.joinToString(" ")},${bytes.toLong()}\n")
            println(String.format(Locale.ROOT, "%-8s %-30s MOLAP %7.1f MB (%5.1f bytes a row)   Kotlin DataFrame %7.1f MB (%5.1f)   %.2f times",
                way, options.joinToString(" "), molap.first / MB, molap.first / rows, kotlin.first / MB, kotlin.first / rows, kotlin.first / molap.first))
        }
        // for benchmark/memory/memory_benchmark.py, which puts them with those of the Python libraries
        System.getenv("MEMORY_OUT")?.let { File(it, "memory-jvm.csv").writeText("# JVM ${System.getProperty("java.version")}, $rows rows\n$table") }
    }

    /** The bytes of a frame of [library] made in [way], and the sum of its values, from a JVM of its own. */
    private fun measure(library: String, way: String, rows: Int, options: List<String>): Pair<Double, Double> {
        val command = listOf(File(System.getProperty("java.home"), "bin/java").path, "-Xmx16g", "-XX:+UseSerialGC", "--add-opens=java.base/java.nio=ALL-UNNAMED") +
            options + listOf("-cp", System.getProperty("java.class.path"), "org.molap.benchmark.dataframe.MemoryBenchmarkKt", library, way, "$rows")
        val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val lines = process.inputStream.bufferedReader().readLines()
        assertEquals(0, process.waitFor(), "$command: $lines")
        val (bytes, sum) = lines.single { it.startsWith("RESULT ") }.split(' ').drop(1).map { it.toDouble() }
        return bytes to sum
    }

    private companion object {
        const val MB = 1048576.0
    }
}

/** The frames held before the first measure, so that what the library itself keeps (classes, buffers) is there already. */
private const val FIRST = 2

/** The frames added between the two measures. */
private const val COPIES = 5

private fun used(): Long {
    repeat(4) { System.gc(); Thread.sleep(50) }
    return Runtime.getRuntime().run { totalMemory() - freeMemory() }
}

/** Prints the bytes of a frame of the library `args[0]` made in the way `args[1]`, of `args[2]` rows, and the sum of its values. */
fun main(args: Array<String>) {
    val (library, way) = args
    val rows = args[2].toInt()
    val names = Array(1000) { "cat-$it" }

    fun frame(): Any {
        val random = Random(42)
        val category = arrayOfNulls<String>(rows)
        val value = DoubleArray(rows)
        val qty = IntArray(rows)
        for (i in 0 until rows) { category[i] = names[random.nextInt(1000)]; value[i] = random.nextDouble(); qty[i] = random.nextInt(100) }
        if (way == "csv") {
            val csv = buildString {
                append("id,category,value,qty\n")
                for (i in 0 until rows) append(i).append(',').append(category[i]).append(',').append(value[i]).append(',').append(qty[i]).append('\n')
            }
            return if (library == "molap") ColumnStoreDataFrame.readCsv(csv) else KDataFrame.readCsvStr(csv)
        }
        val text = category.map { it!! }
        return if (library == "molap") {
            columnStoreOf("id" to IntColumn(IntArray(rows) { it }), "category" to dataColumnOf(String::class, text), "value" to DoubleColumn(value), "qty" to IntColumn(qty))
        } else {
            dataFrameOf(
                DataColumn.createValueColumn("id", List(rows) { it }), DataColumn.createValueColumn("category", text),
                DataColumn.createValueColumn("value", value.toList()), DataColumn.createValueColumn("qty", qty.toList()),
            )
        }
    }

    // Every cell read, so that nothing is left to load, and the values compared
    fun sum(frame: Any): Double {
        var s = 0.0
        if (frame is ColumnStoreDataFrame<*, *>) {
            @Suppress("UNCHECKED_CAST") val f = frame as ColumnStoreDataFrame<Int, String>
            for (r in 0 until rows) s += (f.getValueAt(r, "id") as Int) + (f.getValueAt(r, "value") as Double) + (f.getValueAt(r, "qty") as Int) + (f.getValueAt(r, "category") as String).length
        } else {
            val f = frame as KDataFrame<*>
            for (r in 0 until rows) s += (f["id"][r] as Int) + (f["value"][r] as Double) + (f["qty"][r] as Int) + (f["category"][r] as String).length
        }
        return s
    }

    val frames = ArrayList<Any>()
    repeat(FIRST) { frames += frame() }
    val sum = sum(frames.first())
    // Two of them alone in a heap dump (a third argument, its file), for a profiler to tell their retained sizes
    if (args.size > 3) {
        java.lang.management.ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean::class.java).dumpHeap(args[3], true)
        println("${frames.size} frames in ${args[3]}")
        return
    }
    val before = used()
    repeat(COPIES) { frames += frame() }
    val after = used()
    check(frames.size == FIRST + COPIES)
    println("RESULT ${(after - before).toDouble() / COPIES} $sum")
}
