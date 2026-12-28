/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.benchmark.db

import org.molap.dataframe.*
import java.util.Random

/**
 * The questions of the db-benchmark ([DbBenchmark]) on frames of the same shape made here rather than read (seconds
 * rather than half a minute), each answered as many times as asked: to find where the time of the first and of the later
 * answers goes while working on the kernels. Its times are not the benchmark's.
 *
 *     java -cp … org.molap.benchmark.db.DbProbeKt <groupby|join> <times> [questions, from 1, separated by commas]
 */
fun main(args: Array<String>) {
    val n = Integer.getInteger("rows", 10_000_000)
    val times = args[1].toInt()
    val only = args.getOrNull(2)?.split(",")?.map { it.toInt() }
    val random = Random(1)
    fun ints(range: Int) = IntArray(n) { random.nextInt(range) + 1 }
    fun strings(codes: IntArray, format: String, range: Int) = DictionaryColumn(codes, List(range) { format.format(it + 1) }, String::class)
    // names made when asked for: ten million of them otherwise
    fun names(codes: IntArray, range: Int) = DictionaryColumn(codes, object : AbstractList<String>() {
        override val size: Int get() = range
        override fun get(index: Int): String = "id${index + 1}"
    }, String::class)
    fun doubles(size: Int) = DoubleColumn(DoubleArray(size) { random.nextInt(100_000_000) / 1e6 })
    val questions = ArrayList<Pair<String, () -> DataFrame<*, String, *>>>()
    fun q(name: String, answer: () -> DataFrame<*, String, *>) { questions.add(name to answer) }
    fun less(a: IntArray) = IntArray(a.size) { a[it] - 1 }
    if (args[0] == "groupby") {
        val x = columnStoreOf(
            "id1" to strings(less(ints(100)), "id%03d", 100), "id2" to strings(less(ints(100)), "id%03d", 100),
            "id3" to strings(less(ints(n / 100)), "id%010d", n / 100), "id4" to IntColumn(ints(100)), "id5" to IntColumn(ints(100)),
            "id6" to IntColumn(ints(n / 100)), "v1" to IntColumn(ints(5)), "v2" to IntColumn(ints(15)), "v3" to doubles(n),
        )
        q("id1") { x.groupBy("id1").sum("v1") }
        q("id1:2") { x.groupBy("id1", "id2").sum("v1") }
        q("id3") { x.groupBy("id3").aggregate { sum("v1"); mean("v3") } }
        q("mean4") { x.groupBy("id4").mean("v1", "v2", "v3") }
        q("sum6") { x.groupBy("id6").sum("v1", "v2", "v3") }
        q("medsd") { x.groupBy("id4", "id5").aggregate { median("v3", into = "median_v3"); std("v3", into = "sd_v3") } }
        q("maxmin") { x.groupBy("id3").aggregate { max("v1", into = "a"); min("v2", into = "b") }.addComputed("r") { col("a") - col("b") }.select("id3", "r").toColumnStore() }
        q("top2") { x.groupBy("id6").sortByDescending("v3").head(2).select("id6", "v3").rename("v3" to "l").toColumnStore() }
        q("corr") { x.groupBy("id2", "id4").aggregate { corr("v1", "v2", into = "r") }.addComputed("r2") { col("r") * col("r") }.select("id2", "id4", "r2").toColumnStore() }
        q("six") { x.groupBy("id1", "id2", "id3", "id4", "id5", "id6").aggregate { sum("v3"); count("count") } }
    } else {
        // nine rows of ten match, as in the benchmark
        fun keys(k: Int): Pair<IntArray, IntArray> {
            val all = IntArray(k + k / 10) { it + 1 }
            for (i in all.size - 1 downTo 1) { val j = random.nextInt(i + 1); val t = all[i]; all[i] = all[j]; all[j] = t }
            return all.copyOfRange(0, k) to all.copyOfRange(k / 10, all.size)
        }
        val (x1, small1) = keys(10)
        val (x2, medium2) = keys(10_000)
        val (x3, big3) = keys(n)
        fun pick(from: IntArray, size: Int) = IntArray(size) { from[random.nextInt(from.size)] }
        val id1 = pick(x1, n); val id2 = pick(x2, n); val id3 = pick(x3, n)
        val x = columnStoreOf(
            "id1" to IntColumn(id1), "id2" to IntColumn(id2), "id3" to IntColumn(id3), "id4" to names(less(id1), 11),
            "id5" to names(less(id2), 11_000), "id6" to names(less(id3), n + n / 10), "v1" to doubles(n),
        )
        val small = columnStoreOf("id1" to IntColumn(small1), "id4" to names(less(small1), 11), "v2" to doubles(10))
        val m1 = pick(small1, 10_000)
        val medium = columnStoreOf(
            "id1" to IntColumn(m1), "id2" to IntColumn(medium2), "id4" to names(less(m1), 11), "id5" to names(less(medium2), 11_000), "v2" to doubles(10_000),
        )
        val b1 = pick(small1, n); val b2 = pick(medium2, n)
        val big = columnStoreOf(
            "id1" to IntColumn(b1), "id2" to IntColumn(b2), "id3" to IntColumn(big3), "id4" to names(less(b1), 11), "id5" to names(less(b2), 11_000),
            "id6" to names(less(big3), n + n / 10), "v2" to doubles(n),
        )
        q("small") { x.innerJoin(small, "id1") { "small_$it" }.toColumnStore() }
        q("medium") { x.innerJoin(medium, "id2") { "medium_$it" }.toColumnStore() }
        q("outer") { x.leftJoin(medium, "id2") { "medium_$it" }.toColumnStore() }
        q("factor") { x.innerJoin(medium, "id5") { "medium_$it" }.toColumnStore() }
        q("big") { x.innerJoin(big, "id3") { "big_$it" }.toColumnStore() }
    }
    val sums = DoubleArray(times)
    for ((k, question) in questions.withIndex()) {
        if (only != null && k + 1 !in only) continue
        val line = StringBuilder(question.first.padEnd(8))
        for (t in 0 until times) {
            System.gc()
            val start = System.nanoTime()
            val rows = question.second().rowCount
            val time = (System.nanoTime() - start) / 1e6
            sums[t] += time
            if (System.getProperty("trace") != null) println("RUN ${question.first} ${t + 1}: %.0f ms, the above".format(time))
            line.append(" %6.0f".format(time))
            if (rows < 0) error("no rows")
        }
        println(line)
    }
    println("total   " + sums.joinToString("") { " %6.0f".format(it) })
}
