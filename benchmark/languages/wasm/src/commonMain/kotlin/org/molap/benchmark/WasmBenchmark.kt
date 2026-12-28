/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.benchmark

import org.molap.api.Frame

/*
 * MOLAP on Kotlin/Wasm against MOLAP on Kotlin/JS, both on Node.js, on the common benchmark of every language
 * (benchmark/languages/README.md): the twelve operations on the million rows of dataset.csv through
 * org.molap.api.Frame, the API of the npm package and of the C library, each view copied with collect() inside the timing;
 * 2 warm-up runs, then the median of 5, a collection between runs outside the timing.
 *
 * The same program is compiled to both. The Kotlin/JS run writes its times and check values to JS_TIMES; the Kotlin/Wasm
 * run, which follows it, checks its own values against them and writes OUT (wasm-kotlin-js.json): Kotlin/Wasm as MOLAP,
 * Kotlin/JS as the other. ./gradlew :molap-benchmark-wasm:bench runs both.
 */

internal expect val platform: String
internal expect fun now(): Double
internal expect fun env(name: String): String?
internal expect fun readText(path: String): String
internal expect fun writeText(path: String, text: String)
internal expect fun exists(path: String): Boolean
internal expect fun temporaryFile(name: String): String
internal expect fun collectGarbage()
internal expect fun machine(): String
internal expect fun loadAverage(): Double
internal expect fun today(): String

private const val WARMUP = 2
private const val RUNS = 5
private const val CATEGORIES = 1000

private val OPERATIONS = listOf(
    "Read CSV", "Filter", "Computed column", "Sort by value", "Sort by category", "Group by, sum",
    "Group by, 3 aggregates", "Join", "Filter, group by", "Unique", "Value counts", "Write CSV",
)

/** The median time of [RUNS] runs of [block] after [WARMUP], in milliseconds, and its last result. */
private fun <T> time(block: () -> T): Pair<Double, T> {
    var result: T? = null
    repeat(WARMUP) { result = block(); collectGarbage() }
    val times = DoubleArray(RUNS)
    for (i in 0 until RUNS) {
        val start = now()
        result = block()
        times[i] = now() - start
        collectGarbage()
    }
    times.sort()
    @Suppress("UNCHECKED_CAST")
    return times[RUNS / 2] to (result as T)
}

/** A hash of the order of the [values] (the same on every platform: Long arithmetic). */
private fun orderHash(values: IntArray): Long {
    var h = 17L
    for (v in values) h = h * 31 + v
    return h
}

/** The sum of a column of numbers. */
private fun Frame.sum(column: String): Double = doubles(column).sum()

/** The value per category of a grouped [frame], as category=value lines in the order of the categories. */
private fun groups(frame: Frame, column: String): Double {
    val keys = frame.strings("category")
    val values = frame.doubles(column)
    var check = 0.0
    // each group weighted by its category's number, so that a value in the wrong group changes the check
    for (i in keys.indices) check += values[i] * (keys[i]!!.removePrefix("cat-").toInt() + 1)
    return check
}

/** Runs the benchmark on the data set at the path that the environment variable `DATASET` gives. */
fun main() {
    val dataset = env("DATASET") ?: error("DATASET is not set: run ./gradlew :molap-benchmark-wasm:bench")
    check(exists(dataset)) { "No $dataset: run benchmark/run.sh or python3 benchmark/languages/make_dataset.py" }
    val csv = temporaryFile("molap-${platform.substringAfter('/').lowercase()}.csv")
    println("$platform on ${machine()}: $dataset")

    val times = LinkedHashMap<String, Double>()
    val checks = LinkedHashMap<String, String>()
    fun <T> measure(name: String, block: () -> T): T {
        val (ms, result) = time(block)
        times[name] = ms
        println("  ${name.padEnd(24)} ${((ms * 100).toLong() / 100.0).toString().padStart(10)} ms")
        return result
    }

    val df = measure("Read CSV") { Frame.readCsv(readText(dataset)) }
    checks["Read CSV: rows"] = df.rowCount.toString()
    checks["Read CSV: types"] = listOf("id", "category", "value", "qty").joinToString { df.columnType(it) }
    val categories = Frame.of(
        arrayOf("category", "region", "weight"),
        arrayOf(
            Array(CATEGORIES) { "cat-$it" },
            Array(CATEGORIES) { "region-${it % 10}" },
            DoubleArray(CATEGORIES) { it / 1000.0 },
        ),
    )

    checks["Filter: rows"] = measure("Filter") { df.filter("value > 0.5").collect() }.rowCount.toString()
    checks["Computed column: sum"] = measure("Computed column") { df.withColumn("amount", "value * qty").collect() }.sum("amount").toString()
    checks["Sort by value: order"] = orderHash(measure("Sort by value") { df.sort(arrayOf("value")).collect() }.ints("id")).toString()
    checks["Sort by category: order"] = orderHash(measure("Sort by category") { df.sort(arrayOf("category")).collect() }.ints("id")).toString()
    checks["Group by, sum"] = groups(measure("Group by, sum") { df.groupBy("category").agg("sum(value) as value").collect() }, "value").toString()
    val three = measure("Group by, 3 aggregates") {
        df.groupBy("category").agg("sum(value) as value_sum", "mean(qty) as qty_mean", "count() as n").collect()
    }
    checks["Group by, 3 aggregates"] = listOf("value_sum", "qty_mean", "n").joinToString { groups(three, it).toString() }
    val joined = measure("Join") { df.join(categories, arrayOf("category")).collect() }
    checks["Join"] = "${joined.rowCount} ${joined.sum("weight")}"
    checks["Filter, group by"] = groups(measure("Filter, group by") {
        df.filter("value > 0.5").groupBy("category").agg("sum(qty) as qty").collect()
    }, "qty").toString()
    checks["Unique"] = measure("Unique") { df.select("category").distinct().collect() }.strings("category").sortedBy { it }.joinToString(",").hashCode().toString()
    checks["Value counts"] = groups(measure("Value counts") { df.valueCounts("category").collect() }, "count").toString()
    measure("Write CSV") { writeText(csv, df.toCsv()) }
    val written = readText(csv)
    checks["Write CSV: lines"] = written.count { it == '\n' }.toString()
    checks["Write CSV: rows read back"] = Frame.readCsv(written).rowCount.toString()

    val record = buildString {
        for ((name, ms) in times) append("time\t$name\t$ms\n")
        for ((name, value) in checks) append("check\t$name\t$value\n")
    }
    if (platform == "Kotlin/JS") {
        writeText(env("JS_TIMES")!!, record)
        println("Kotlin/JS times in ${env("JS_TIMES")}")
        return
    }

    // Kotlin/Wasm: checked against Kotlin/JS and DuckDB-Wasm, then a file of results for each
    val version = env("MOLAP_VERSION") ?: "?"
    val load = (loadAverage() * 100).toLong() / 100.0
    val common = "Every result checked against MOLAP's (row counts, sums, the order of the ids after the sorts, the values " +
        "per category, the CSV written read back). Write CSV writes the file. Node.js with --max-old-space-size=8192 " +
        "--expose-gc (a collection between runs, outside the timing); 2 warm-up runs, then the median of 5. Load average " +
        "at the end of the run: $load."
    val kotlinJs = Other(readText(env("JS_TIMES")!!), "Kotlin/JS")
    write(env("OUT")!!, "Kotlin/Wasm", "MOLAP on Kotlin/JS", "Node.js: MOLAP on Kotlin/Wasm vs Kotlin/JS", df.rowCount, times, checks, kotlinJs,
        "MOLAP $version compiled from Kotlin to WebAssembly (Kotlin/Wasm, with WasmGC) and to JavaScript (Kotlin/JS), " +
            "the same benchmark program in both (benchmark/languages/wasm), on the same Node.js, one thread: the twelve " +
            "operations through org.molap.api.Frame, the API of the npm package and of the C library; its filters, sorts, " +
            "computed columns, joins and aggregations are views, each copied with collect() inside the timing. Read CSV " +
            "includes reading the file as text. $common")
    val duckdbTimes = env("DUCKDB_TIMES")
    if (duckdbTimes != null && exists(duckdbTimes)) {
        val duckdb = Other(readText(duckdbTimes), "DuckDB-Wasm")
        write(env("OUT_DUCKDB")!!, "WebAssembly", "DuckDB-Wasm", "WebAssembly: MOLAP vs DuckDB-Wasm", df.rowCount, times, checks, duckdb,
            "${duckdb.about.getValue("library")} (DuckDB ${duckdb.about["duckdb"]} compiled to WebAssembly), its synchronous " +
                "build for Node.js, on the main thread (DuckDB's threads setting: ${duckdb.about["threads"]}), in SQL: each result materialised as a table inside DuckDB (CREATE OR REPLACE TABLE … AS SELECT), " +
                "read_csv(path) for Read CSV, COPY … TO for Write CSV, ORDER BY category, id for the stable sort by category " +
                "(benchmark/languages/wasm/duckdb, npm run bench). MOLAP $version compiled to WebAssembly (Kotlin/Wasm, " +
                "with WasmGC) on the same Node.js, one thread, through org.molap.api.Frame (the API of the npm package and of " +
                "the C library); its filters, sorts, computed columns, joins and aggregations are views, each copied with " +
                "collect() inside the timing; its Read CSV includes reading the file as text. $common")
    }
}

/** The times and check values of another run (Kotlin/JS or DuckDB-Wasm), from the lines it wrote. */
private class Other(record: String, val name: String) {
    private val lines = record.lines().filter { it.isNotEmpty() }.map { it.split('\t') }
    val about = lines.filter { it[0] == "about" }.associate { it[1] to it[2] }
    val times = lines.filter { it[0] == "time" }.associate { it[1] to it[2].toDouble() }
    val checks = lines.filter { it[0] == "check" }.associate { it[1] to it[2] }
}

/** The file of results of Kotlin/Wasm (MOLAP) against [other], after checking that every value [other] checked is the same. */
private fun write(
    out: String, language: String, library: String, title: String, rows: Int, times: Map<String, Double>, checks: Map<String, String>, other: Other,
    notes: String,
) {
    val problems = other.checks.filter { (name, value) -> !same(value, checks[name]) }
        .map { (name, value) -> "$name: Kotlin/Wasm ${checks[name]}, ${other.name} $value" }
    check(problems.isEmpty()) { "Kotlin/Wasm and ${other.name} differ:\n  " + problems.joinToString("\n  ") }
    check(other.checks.size >= checks.size - 1) { "${other.name} checked only ${other.checks.keys}" }
    val json = buildString {
        append("{\n")
        append("  \"language\": ${quote(language)},\n")
        append("  \"library\": ${quote(library)},\n")
        append("  \"machine\": ${quote(machine())},\n")
        append("  \"date\": \"${today()}\",\n")
        append("  \"rows\": $rows,\n")
        append("  \"title\": ${quote(title)},\n")
        append("  \"source\": \"benchmark/languages/wasm (./gradlew :molap-benchmark-wasm:bench)\",\n")
        append("  \"notes\": ${quote(notes)},\n")
        append("  \"operations\": [\n")
        append(OPERATIONS.joinToString(",\n") { name ->
            "    { \"name\": ${quote(name)}, \"molap_ms\": ${round(times.getValue(name))}, \"other_ms\": ${round(other.times.getValue(name))} }"
        })
        append("\n  ]\n}\n")
    }
    writeText(out, json)
    println("Written $out")
}

/** Two check values the same: equal, or numbers equal to 1e-9 (sums in another order). */
private fun same(a: String, b: String?): Boolean {
    if (b == null) return false
    if (a == b) return true
    val x = a.split(", ", " ")
    val y = b.split(", ", " ")
    return x.size == y.size && x.indices.all { i ->
        val u = x[i].toDoubleOrNull()
        val v = y[i].toDoubleOrNull()
        if (u == null || v == null) x[i] == y[i] else kotlin.math.abs(u - v) <= 1e-9 * maxOf(1.0, kotlin.math.abs(u), kotlin.math.abs(v))
    }
}

/** [ms] to four significant digits, as the other harnesses. */
private fun round(ms: Double): String {
    if (ms <= 0.0) return "0.0"
    var digits = 0 // the digits after the point (negative: zeros before it)
    while (ms * pow10(digits) < 1000) digits++
    while (ms * pow10(digits) >= 10000) digits--
    return if (digits >= 0) (kotlin.math.round(ms * pow10(digits)) / pow10(digits)).toString()
    else (kotlin.math.round(ms / pow10(-digits)) * pow10(-digits)).toString()
}

private fun pow10(n: Int): Double {
    var p = 1.0
    repeat(n) { p *= 10 }
    return p
}

private fun quote(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
