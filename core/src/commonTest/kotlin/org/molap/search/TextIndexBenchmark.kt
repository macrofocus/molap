/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.search

import org.molap.dataframe.benchmarkNanos
import org.molap.dataframe.benchmarkSetting
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.subset.SubsetDataFrame
import kotlin.random.Random
import kotlin.test.Test

/**
 * The time of the search of a catalogue, in common code on each platform (JVM,
 * Wasm on Node.js): a [TextIndex] of synthetic product names (3 to 8 words of a vocabulary of 50,000 with Zipf-like
 * frequencies, accents among them), brands and codes with dashes, built in steps of 10,000 rows (as a browser would,
 * a step per frame), written and read; then queries typed letter by letter, alone and through the search dimension
 * of a [SubsetDataFrame] with a facet. Runs only with MOLAP_BENCHMARK set to the number of rows
 * (`MOLAP_BENCHMARK=1000000 ./gradlew :molap:jvmTest --tests '*TextIndexBenchmark*'`, `:molap:wasmJsNodeTest` for
 * Wasm); prints a Markdown table.
 */
class TextIndexBenchmark {
    @Test
    fun search() {
        val rows = benchmarkSetting("MOLAP_BENCHMARK")?.toIntOrNull() ?: return
        val random = Random(42)
        val syllables = listOf("ka", "lo", "mi", "ne", "su", "té", "ra", "vo", "bé", "di", "po", "ün", "ga", "zé", "fi", "ho")
        val vocabulary = Array(50_000) { i -> buildString { var k = i; repeat(2 + i % 3) { append(syllables[k % syllables.size]); k = k / syllables.size + it * 7 } } + if (i % 10 == 0) "$i" else "" }
        fun word(): String = vocabulary[(vocabulary.size * random.nextDouble().let { it * it * it }).toInt()]
        val names = List(rows) { List(random.nextInt(3, 9)) { word() }.joinToString(" ") }
        val brands = List(rows) { "Brand" + random.nextInt(2000) }
        val codes = List(rows) { "${random.nextInt(100, 999)}-${random.nextInt(1000, 9999)}-${random.nextInt(10, 99)}" }
        val categories = List(rows) { "cat" + random.nextInt(30) }
        val frame = columnStoreOf(
            "name" to dataColumnOf(String::class, names),
            "brand" to dataColumnOf(String::class, brands),
            "code" to dataColumnOf(String::class, codes),
            "category" to dataColumnOf(String::class, categories),
        )
        val results = ArrayList<List<String>>()
        fun row(what: String, ms: Double, note: String = "") { results.add(listOf(what, fmt(ms), note)) }

        var start = benchmarkNanos()
        val builder = TextIndex.builder(frame, listOf("name", "brand", "code"))
        var longestStep = 0.0
        while (!builder.isComplete) {
            val s = benchmarkNanos()
            builder.add(builder.nextRow, minOf(rows, builder.nextRow + 10_000))
            longestStep = maxOf(longestStep, (benchmarkNanos() - s) / 1e6)
        }
        val addTime = (benchmarkNanos() - start) / 1e6
        start = benchmarkNanos()
        var longestPreparation = 0.0
        var preparations = 0
        do {
            val s = benchmarkNanos()
            val done = builder.prepare()
            longestPreparation = maxOf(longestPreparation, (benchmarkNanos() - s) / 1e6)
            preparations++
        } while (!done)
        val prepareTime = (benchmarkNanos() - start) / 1e6
        start = benchmarkNanos()
        val index = builder.build()
        val buildTime = (benchmarkNanos() - start) / 1e6
        row("Rows added (3 columns)", addTime, "longest step of 10,000 rows ${fmt(longestStep)} ms")
        row("Index prepared (words sorted, postings placed)", prepareTime, "$preparations steps, longest ${fmt(longestPreparation)} ms")
        row("Index built", buildTime, "${index.wordCount} words, ${index.postingCount} postings")
        start = benchmarkNanos()
        val bytes = index.write()
        row("Written", (benchmarkNanos() - start) / 1e6, "${bytes.size / 1024} KB")
        start = benchmarkNanos()
        val read = TextIndex.read(bytes)
        row("Read", (benchmarkNanos() - start) / 1e6, "")

        val typed = names[rows / 2].split(' ').take(3).joinToString(" ")
        for (n in 1..typed.length) {
            val query = typed.substring(0, n)
            if (query.endsWith(" ")) continue
            val times = DoubleArray(5) { val s = benchmarkNanos(); read.matches(query); (benchmarkNanos() - s) / 1e6 }.sortedArray()
            row("matches(\"$query\")", times[2], "${read.matches(query)!!.size} rows")
        }
        val code = codes[rows / 3].replace("-", "")
        row("matches(\"$code\") (a code)", DoubleArray(5) { val s = benchmarkNanos(); read.matches(code); (benchmarkNanos() - s) / 1e6 }.sortedArray()[2], "${read.matches(code)!!.size} rows")
        val ranked = typed.split(' ').first().take(2)
        row("matchesRanked(\"$ranked\", 50)", DoubleArray(5) { val s = benchmarkNanos(); read.matchesRanked(ranked, 50); (benchmarkNanos() - s) / 1e6 }.sortedArray()[2], "${read.matches(ranked)!!.size} rows")

        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val facet = subset.getCategoricalDimension("category")
        val search = subset.getSearchDimension()
        facet.filterExact("cat1", "cat2")
        for (query in listOf(typed.take(2), typed.take(4), typed, "")) {
            val s = benchmarkNanos()
            search.search(query, read)
            row("Search dimension \"$query\" with a facet", (benchmarkNanos() - s) / 1e6, "${subset.rowCount} rows kept")
        }

        println("Text index, $rows rows")
        println("| Step | Time (ms) | |")
        println("|---|---:|---|")
        for (r in results) println("| ${r.joinToString(" | ")} |")
    }

    private fun fmt(ms: Double) = ((ms * 10).toLong() / 10.0).toString()
}
