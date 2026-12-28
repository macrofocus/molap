/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.benchmark.dataframe

import org.jetbrains.kotlinx.dataframe.AnyFrame
import org.jetbrains.kotlinx.dataframe.DataColumn
import org.jetbrains.kotlinx.dataframe.api.add
import org.jetbrains.kotlinx.dataframe.api.concat
import org.jetbrains.kotlinx.dataframe.api.convert
import org.jetbrains.kotlinx.dataframe.api.corr
import org.jetbrains.kotlinx.dataframe.api.cumSum
import org.jetbrains.kotlinx.dataframe.api.excludeJoin
import org.jetbrains.kotlinx.dataframe.api.filterJoin
import org.jetbrains.kotlinx.dataframe.api.first
import org.jetbrains.kotlinx.dataframe.api.gather
import org.jetbrains.kotlinx.dataframe.api.innerJoinWith
import org.jetbrains.kotlinx.dataframe.api.leftJoin
import org.jetbrains.kotlinx.dataframe.api.median
import org.jetbrains.kotlinx.dataframe.api.minBy
import org.jetbrains.kotlinx.dataframe.api.parse
import org.jetbrains.kotlinx.dataframe.api.pivotMatches
import org.jetbrains.kotlinx.dataframe.api.rowSum
import org.jetbrains.kotlinx.dataframe.api.select
import org.jetbrains.kotlinx.dataframe.api.shuffle
import org.jetbrains.kotlinx.dataframe.api.std
import org.jetbrains.kotlinx.dataframe.api.take
import org.jetbrains.kotlinx.dataframe.api.to
import org.jetbrains.kotlinx.dataframe.api.where
import org.jetbrains.kotlinx.dataframe.api.withItself
import org.jetbrains.kotlinx.dataframe.api.aggregate
import org.jetbrains.kotlinx.dataframe.api.cast
import org.jetbrains.kotlinx.dataframe.api.count
import org.jetbrains.kotlinx.dataframe.api.dataFrameOf
import org.jetbrains.kotlinx.dataframe.api.distinctBy
import org.jetbrains.kotlinx.dataframe.api.filter
import org.jetbrains.kotlinx.dataframe.api.groupBy
import org.jetbrains.kotlinx.dataframe.api.innerJoin
import org.jetbrains.kotlinx.dataframe.api.into
import org.jetbrains.kotlinx.dataframe.api.max
import org.jetbrains.kotlinx.dataframe.api.mean
import org.jetbrains.kotlinx.dataframe.api.min
import org.jetbrains.kotlinx.dataframe.api.sortBy
import org.jetbrains.kotlinx.dataframe.api.sortByDesc
import org.jetbrains.kotlinx.dataframe.api.sum
import org.jetbrains.kotlinx.dataframe.io.readParquet
import org.molap.io.ByteArraySink
import org.molap.parquet.Codec
import org.molap.parquet.ParquetOptions
import org.molap.parquet.readParquet
import org.molap.parquet.writeParquet
import org.jetbrains.kotlinx.dataframe.api.toDataFrame
import org.jetbrains.kotlinx.dataframe.api.toList
import org.jetbrains.kotlinx.dataframe.io.readCsvStr
import org.jetbrains.kotlinx.dataframe.api.at
import org.jetbrains.kotlinx.dataframe.api.describe
import org.jetbrains.kotlinx.dataframe.api.pivotCounts
import org.jetbrains.kotlinx.dataframe.api.update
import org.jetbrains.kotlinx.dataframe.api.valueCounts
import org.jetbrains.kotlinx.dataframe.api.with
import org.jetbrains.kotlinx.dataframe.io.toCsvStr
import org.jetbrains.kotlinx.dataframe.io.toJson
import org.molap.csv.toCsv
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.addComputed
import org.molap.dataframe.concat
import org.molap.dataframe.convert
import org.molap.dataframe.corr
import org.molap.dataframe.cumSum
import org.molap.dataframe.excludeJoin
import org.molap.dataframe.filterJoin
import org.molap.dataframe.gather
import org.molap.dataframe.joinWith
import org.molap.dataframe.leftJoin
import org.molap.dataframe.median
import org.molap.dataframe.parse
import org.molap.dataframe.pivotMatches
import org.molap.dataframe.rowSum
import org.molap.dataframe.joinWhere
import org.molap.dataframe.select
import org.molap.dataframe.shuffle
import org.molap.dataframe.std
import org.molap.dataframe.take
import org.molap.dataframe.update
import org.molap.dataframe.describe
import org.molap.dataframe.filterDouble
import org.molap.dataframe.pivotCounts
import org.molap.dataframe.valueCounts
import org.molap.json.toJson
import org.molap.csv.readCsv
import org.molap.dataframe.ColumnKey
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.FilterDataFrame
import org.molap.dataframe.IntColumn
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.SimpleDataFrame
import org.molap.dataframe.SingleSortKey
import org.molap.dataframe.SortOrder
import org.molap.dataframe.add
import org.molap.dataframe.columnOf
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.distinct
import org.molap.dataframe.filter
import org.molap.dataframe.get
import org.molap.dataframe.getSum
import org.molap.dataframe.groupBy
import org.molap.dataframe.innerJoin

import org.molap.dataframe.max
import org.molap.dataframe.mean
import org.molap.dataframe.min
import org.molap.dataframe.orderRows
import org.molap.dataframe.readValues
import org.molap.dataframe.sortBy
import org.molap.dataframe.sortByDescending
import org.molap.dataframe.sum
import org.molap.dataframe.toColumnStore
import org.molap.dataframe.toDataFrame
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.kotlinx.dataframe.DataFrame as KDataFrame

/**
 * Times the same operations on MOLAP and on Kotlin DataFrame (org.jetbrains.kotlinx:dataframe), over the same values:
 * building, statistics of a column, reading cells, filtering, sorting, grouping, distinct rows, joining, a computed
 * column and parsing CSV. Each operation runs a few times to warm up the JIT, then the median of the measured runs is
 * printed. The number of rows is DATAFRAME_BENCHMARK_ROWS (a million by default).
 *
 * MOLAP twice: its data frame of rows held row by row ([SimpleDataFrame], what DataFrame.readCsv gives) with its
 * former API (FilterDataFrame, orderRows, the cube), and its [ColumnStoreDataFrame] (columns unboxed, strings in
 * dictionaries) with the API in the style of Kotlin DataFrame (filter, sortBy, groupBy, innerJoin…). The ratio is that
 * of Kotlin DataFrame to the column store: above 1, MOLAP is faster.
 *
 * With DATAFRAME_BENCHMARK_OUT (a directory), the generated rows are written there (dataset.csv), for the benchmark of
 * pandas to time the same values (benchmark/python_benchmark.py), and so are the results (results-jvm.csv).
 */
class DataFrameComparisonBenchmark {
    private data class Rec(val id: Int, val category: String, val value: Double, val qty: Int)

    private val rows = System.getenv("DATAFRAME_BENCHMARK_ROWS")?.toInt() ?: 1_000_000
    private val categories = 1000

    private val records: List<Rec> by lazy {
        val random = Random(42)
        List(rows) { Rec(it, "cat-${random.nextInt(categories)}", random.nextDouble(), random.nextInt(100)) }
    }

    private class Result(val name: String, val legacy: Double, val store: Double, val kotlin: Double)

    private val results = mutableListOf<Result>()

    private val out: java.io.File? = System.getenv("DATAFRAME_BENCHMARK_OUT")?.let { java.io.File(it).apply { mkdirs() } }

    private fun quoted(text: String) = "\"" + text.replace("\"", "\"\"") + "\""

    private fun ms(value: Double) = if (value.isNaN()) "" else String.format(java.util.Locale.ROOT, "%.4f", value)

    private fun writeDataset(directory: java.io.File) {
        java.io.File(directory, "dataset.csv").bufferedWriter().use { w ->
            w.append("id,category,value,qty\n")
            for (r in records) w.append(r.id.toString()).append(',').append(r.category).append(',').append(r.value.toString()).append(',').append(r.qty.toString()).append('\n')
        }
    }

    private fun writeResults(directory: java.io.File, heap: Triple<Long, Long, Long>) {
        java.io.File(directory, "results-jvm.csv").bufferedWriter().use { w ->
            w.append("operation,molap_legacy_ms,molap_store_ms,kotlin_dataframe_ms\n")
            for (r in results) w.append(quoted(r.name)).append(',').append(ms(r.legacy)).append(',').append(ms(r.store)).append(',').append(ms(r.kotlin)).append('\n')
            w.append(quoted("retained heap (MB)")).append(',').append(heap.first.toString()).append(',').append(heap.second.toString()).append(',').append(heap.third.toString()).append('\n')
        }
        java.io.File(directory, "environment-jvm.txt").writeText(
            "JVM ${System.getProperty("java.version")} (${System.getProperty("java.vm.name")}), ${System.getProperty("os.name")} ${System.getProperty("os.arch")}, " +
                "${Runtime.getRuntime().availableProcessors()} processors, max heap ${Runtime.getRuntime().maxMemory() shr 20} MB, rows $rows\n")
    }

    private fun median(warmup: Int, runs: Int, block: () -> Any?): Double {
        repeat(warmup) { val _ = block() }
        val times = DoubleArray(runs) {
            val start = System.nanoTime()
            val _ = block()
            (System.nanoTime() - start) / 1e6
        }
        times.sort()
        return times[runs / 2]
    }

    private fun compare(
        name: String,
        warmup: Int = 3,
        runs: Int = 7,
        legacy: (() -> Any?)? = null,
        store: () -> Any?,
        kotlin: (() -> Any?)?,
    ) {
        System.gc()
        val l = legacy?.let { median(warmup, runs, it) } ?: Double.NaN
        System.gc()
        val s = median(warmup, runs, store)
        System.gc()
        val k = kotlin?.let { median(warmup, runs, it) } ?: Double.NaN
        results += Result(name, l, s, k)
        println(String.format("%-40s legacy %9s   column store %9.2f ms   Kotlin DataFrame %9.2f ms   KDF/MOLAP %6.2fx",
            name, if (l.isNaN()) "—" else String.format("%.2f ms", l), s, k, k / s))
    }

    private fun usedMemory(): Long {
        repeat(3) { System.gc(); Thread.sleep(100) }
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    private fun molapLazy(): DataFrame<Rec, String, Any?> = records.toDataFrame(
        "id" to columnOf<Rec, Any?> { it.id },
        "category" to columnOf<Rec, Any?> { it.category },
        "value" to columnOf<Rec, Any?> { it.value },
        "qty" to columnOf<Rec, Any?> { it.qty },
    )

    /** The data frame of rows held row by row: a copy of the records, as readCsv gives. */
    private fun molapSimple(): DataFrame<Int, String, Any?> {
        val lazy = molapLazy()
        return SimpleDataFrame(object : org.molap.dataframe.AbstractDataFrame<Int, String, Any?>() {
            override val rowIndex = org.molap.index.IntegerRangeUniqueIndex(0, rows - 1)
            override val columnIndex = lazy.columnIndex
            override fun getRowClass(row: Int) = Any::class
            override fun getColumnClass(column: String) = lazy.getColumnClass(column)
            override fun getValueAt(row: Int, column: String) = lazy.getValueAt(records[row], column)
        })
    }

    /** The column store built from columns of values, as Kotlin DataFrame from lists. */
    private fun storeFromColumns(): ColumnStoreDataFrame<Int, String> = columnStoreOf(
        "id" to IntColumn(IntArray(rows) { records[it].id }),
        "category" to dataColumnOf(String::class, records.map { it.category }),
        "value" to DoubleColumn(DoubleArray(rows) { records[it].value }),
        "qty" to IntColumn(IntArray(rows) { records[it].qty }),
    )

    private fun storeFromObjects(): ColumnStoreDataFrame<Int, String> = records.toColumnStore(
        "id" to columnOf<Rec, Int> { it.id },
        "category" to columnOf<Rec, String> { it.category },
        "value" to columnOf<Rec, Double> { it.value },
        "qty" to columnOf<Rec, Int> { it.qty },
    )

    private fun kotlinColumns(): AnyFrame = dataFrameOf(
        DataColumn.createValueColumn("id", records.map { it.id }),
        DataColumn.createValueColumn("category", records.map { it.category }),
        DataColumn.createValueColumn("value", records.map { it.value }),
        DataColumn.createValueColumn("qty", records.map { it.qty }),
    )

    @Test
    fun compare() {
        println("Rows: $rows, categories: $categories, JVM ${System.getProperty("java.version")}, max heap ${Runtime.getRuntime().maxMemory() shr 20} MB")
        records
        out?.let { writeDataset(it) }
        // only the data set, for pyarrow to write dataset.parquet from it before the comparison (run.sh)
        if (System.getenv("DATAFRAME_BENCHMARK_DATASET_ONLY") == "1") return

        compare("build from columns", legacy = { molapLazy() }, store = { storeFromColumns() }, kotlin = { kotlinColumns() })
        compare("build from objects", warmup = 2, runs = 5, legacy = { molapSimple() }, store = { storeFromObjects() }, kotlin = { records.toDataFrame() })

        val before = usedMemory()
        val m = molapSimple()
        val mMem = usedMemory() - before
        val cs = storeFromColumns()
        val csMem = usedMemory() - before - mMem
        val k = kotlinColumns()
        val kMem = usedMemory() - before - mMem - csMem
        println(String.format("%-40s legacy %6d MB   column store %6d MB   Kotlin DataFrame %6d MB", "retained heap (incl. shared strings)", mMem shr 20, csMem shr 20, kMem shr 20))

        val expectedSum = records.sumOf { it.value }
        // Kotlin DataFrame keeps the statistics of a column it computed: a fresh column (over the same values) each run
        val values = k["value"].cast<Double>().toList()
        val fresh = ArrayDeque<DataColumn<Double>>()
        fun freshColumn(): DataColumn<Double> = fresh.removeFirstOrNull() ?: DataColumn.createValueColumn("value", values).also { col ->
            repeat(30) { fresh.addLast(DataColumn.createValueColumn("value", values)) }
        }
        // the same for MOLAP, which keeps the statistics of its immutable columns: a fresh column (no copy) each run
        val unboxed = (cs.dataColumn("value") as DoubleColumn).values
        fun freshStore() = columnStoreOf("value" to DoubleColumn(unboxed))
        compare("sum of a column", legacy = { m.getColumn("value")!!.sum() }, store = { freshStore().sum("value") }, kotlin = { freshColumn().sum() })
        compare("sum of a column (both cached)", store = { cs.sum("value") }, kotlin = { k["value"].cast<Double>().sum() })
        assertEquals(expectedSum, m.getColumn("value")!!.sum()!!, 1e-6)
        assertEquals(expectedSum, cs.sum("value"), 1e-6)
        assertEquals(expectedSum, k["value"].cast<Double>().sum(), 1e-6)
        compare("mean, min and max of a column",
            store = { val c = freshStore(); listOf(c.mean("value"), c.min("value"), c.max("value")) },
            kotlin = { val c = freshColumn(); listOf(c.mean(), c.min(), c.max()) })

        val valueKey = ColumnKey.of<String, Double>("value")
        compare("read every cell of a column (by key)",
            legacy = { var s = 0.0; for (r in 0 until rows) s += m.getValueAt(r, "value") as Double; s },
            store = { val c = cs[valueKey]; var s = 0.0; for (r in 0 until rows) s += c.at(r); s },
            kotlin = { val c = k["value"]; var s = 0.0; for (r in 0 until rows) s += c[r] as Double; s })
        compare("read every cell unboxed (MOLAP DoubleColumn)",
            store = { val c = (cs.dataColumn("value") as DoubleColumn).values; var s = 0.0; for (r in 0 until rows) s += c[r]; s },
            kotlin = { val c = k["value"]; var s = 0.0; for (r in 0 until rows) s += c[r] as Double; s })
        compare("read every cell unboxed (TypedColumn.getDouble)",
            store = { val c = cs[valueKey]; var s = 0.0; for (r in 0 until rows) s += c.getDouble(r); s },
            kotlin = { val c = k["value"]; var s = 0.0; for (r in 0 until rows) s += c[r] as Double; s })
        compare("read every cell (row-wise df[r][c])", warmup = 1, runs = 3,
            legacy = { var s = 0.0; for (r in 0 until rows) s += m.getValueAt(r, "value") as Double; s },
            store = { var s = 0.0; for (r in 0 until rows) s += cs[r, valueKey]; s },
            kotlin = { var s = 0.0; for (r in 0 until rows) s += k[r]["value"] as Double; s })

        val expectedCount = records.count { it.value > 0.5 }
        compare("filter value > 0.5 (row predicate)",
            legacy = { FilterDataFrame(m) { m.getValueAt(it, "value") as Double > 0.5 }.rowCount },
            store = { cs.filter { it[valueKey] > 0.5 }.rowCount },
            kotlin = { k.filter { "value"<Double>() > 0.5 }.rowsCount() })
        compare("filter value > 0.5 (column predicate)",
            store = { cs.filterDouble("value") { it > 0.5 }.rowCount },
            kotlin = { k.filter { "value"<Double>() > 0.5 }.rowsCount() })
        compare("filter (column predicate), then copy",
            store = { cs.filterDouble("value") { it > 0.5 }.toColumnStore().rowCount },
            kotlin = { k.filter { "value"<Double>() > 0.5 }.rowsCount() })
        assertEquals(expectedCount, cs.filter { it[valueKey] > 0.5 }.rowCount)
        assertEquals(expectedCount, cs.filterDouble("value") { it > 0.5 }.rowCount)
        assertEquals(expectedCount, k.filter { "value"<Double>() > 0.5 }.rowsCount())

        compare("sort by value", warmup = 2, runs = 5,
            legacy = { m.orderRows(SingleSortKey("value", SortOrder.ASCENDING))!!.let { it.getRowKey(0); it.rowCount } },
            store = { cs.sortBy("value").let { it.getRowKey(0); it.rowCount } },
            kotlin = { k.sortBy("value").rowsCount() })
        compare("sort by value, then copy (toColumnStore)", warmup = 2, runs = 5,
            store = { cs.sortBy("value").toColumnStore().rowCount },
            kotlin = { k.sortBy("value").rowsCount() })
        compare("sort by category (strings)", warmup = 2, runs = 5,
            legacy = { m.orderRows(SingleSortKey("category", SortOrder.ASCENDING))!!.let { it.getRowKey(0); it.rowCount } },
            store = { cs.sortBy("category").let { it.getRowKey(0); it.rowCount } },
            kotlin = { k.sortBy("category").rowsCount() })
        compare("sort by category, value descending", warmup = 2, runs = 5,
            legacy = { m.orderRows(SingleSortKey("category", SortOrder.DESCENDING), SingleSortKey("value", SortOrder.DESCENDING))!!.let { it.getRowKey(0); it.rowCount } },
            store = { cs.sortByDescending("category", "value").let { it.getRowKey(0); it.rowCount } },
            kotlin = { k.sortByDesc("category", "value").rowsCount() })
        assertEquals(k.sortBy("value")["id"].toList(), cs.sortBy("value").readValues("id").toList())

        // A fresh view each time: the cube of a MOLAP data frame keeps the cuboids it computed
        val groupMolap = {
            val view = FilterDataFrame(m)
            val agg = view.aggregate(view.getSum("value") as org.molap.aggregates.aggregation.Aggregation<Any?>).drillDown("category")
            var s = 0.0
            for (g in agg.rows()) s += (agg.getValueAt(g, agg.getColumnKey(agg.columnCount - 1)) as Number).toDouble()
            agg.rowCount
        }
        compare("group by category, sum value", warmup = 2, runs = 5,
            legacy = groupMolap,
            store = { cs.groupBy("category").sum("value").rowCount },
            kotlin = { k.groupBy("category").sum("value").rowsCount() })
        assertEquals(categories, groupMolap())
        assertEquals(categories, cs.groupBy("category").sum("value").rowCount)
        assertEquals(categories, k.groupBy("category").sum("value").rowsCount())
        val molapSums = cs.groupBy("category").sum("value")
        val kotlinSums = k.groupBy("category").sum("value")
        assertEquals(kotlinSums["category"].toList(), molapSums.readValues("category").toList())
        for (g in 0 until categories) assertEquals(kotlinSums["value"][g] as Double, molapSums.getValueAt(g, "value") as Double, 1e-9)

        compare("group by category: sum, mean, count", warmup = 2, runs = 5,
            store = { cs.groupBy("category").aggregate { sum("value", into = "sum"); mean("value", into = "mean"); count("n") }.rowCount },
            kotlin = { k.groupBy("category").aggregate { sum("value") into "sum"; mean("value") into "mean"; count() into "n" }.rowsCount() })
        compare("group by category and qty, sum value", warmup = 2, runs = 5,
            store = { cs.groupBy("category", "qty").sum("value").rowCount },
            kotlin = { k.groupBy("category", "qty").sum("value").rowsCount() })
        assertEquals(k.groupBy("category", "qty").sum("value").rowsCount(), cs.groupBy("category", "qty").sum("value").rowCount)

        val view = FilterDataFrame(m)
        val cached = view.aggregate(view.getSum("value") as org.molap.aggregates.aggregation.Aggregation<Any?>)
        cached.drillDown("category").rowCount
        val grouped = cs.groupBy("category").sum("value").also { it.rowCount }
        compare("group by again (MOLAP views cached)", legacy = { cached.drillDown("category").rowCount }, store = { grouped.rowCount },
            kotlin = { k.groupBy("category").sum("value").rowsCount() })

        compare("distinct categories", warmup = 2, runs = 5,
            store = { cs.distinct("category").rowCount },
            kotlin = { k.distinctBy("category").rowsCount() })
        assertEquals(categories, cs.distinct("category").rowCount)

        val lookupNames = (0 until categories).map { "cat-$it" }
        val lookupStore = columnStoreOf(
            "category" to dataColumnOf(String::class, lookupNames),
            "region" to dataColumnOf(String::class, lookupNames.indices.map { "region-${it % 7}" }),
            "weight" to DoubleColumn(DoubleArray(categories) { it / 10.0 }),
        )
        val lookupKotlin = dataFrameOf(
            DataColumn.createValueColumn("category", lookupNames),
            DataColumn.createValueColumn("region", lookupNames.indices.map { "region-${it % 7}" }),
            DataColumn.createValueColumn("weight", List(categories) { it / 10.0 }),
        )
        compare("inner join on category (rows)", warmup = 2, runs = 5,
            store = { cs.innerJoin(lookupStore, "category").rowCount },
            kotlin = { k.innerJoin(lookupKotlin, "category").rowsCount() })
        compare("inner join on category, then copy", warmup = 2, runs = 5,
            store = { cs.innerJoin(lookupStore, "category").toColumnStore().rowCount },
            kotlin = { k.innerJoin(lookupKotlin, "category").rowsCount() })
        assertEquals(k.innerJoin(lookupKotlin, "category")["region"].toList(), cs.innerJoin(lookupStore, "category").toColumnStore().readValues("region").toList())
        compare("inner join on category, sum a joined column", warmup = 2, runs = 5,
            store = { cs.innerJoin(lookupStore, "category").sum("weight") },
            kotlin = { k.innerJoin(lookupKotlin, "category")["weight"].cast<Double>().sum() })
        assertEquals(k.innerJoin(lookupKotlin, "category")["weight"].cast<Double>().sum(), cs.innerJoin(lookupStore, "category").sum("weight"), 1e-6)

        val qtyKey = ColumnKey.of<String, Int>("qty")
        compare("add value * qty (row lambda), sum it", warmup = 2, runs = 5,
            store = { cs.add("total") { it[valueKey] * it[qtyKey] }.sum("total") },
            kotlin = { k.add("total") { "value"<Double>() * "qty"<Int>() }["total"].cast<Double>().sum() })
        compare("add value * qty (column expression), sum it", warmup = 2, runs = 5,
            store = { cs.addComputed("total") { col("value") * col("qty") }.sum("total") },
            kotlin = { k.add("total") { "value"<Double>() * "qty"<Int>() }["total"].cast<Double>().sum() })
        assertEquals(cs.add("total") { it[valueKey] * it[qtyKey] }.sum("total"), cs.addComputed("total") { col("value") * col("qty") }.sum("total"), 1e-6)

        compare("describe", warmup = 2, runs = 5,
            store = { cs.describe().rowCount },
            kotlin = { k.describe().rowsCount() })
        compare("value counts of category", warmup = 2, runs = 5,
            store = { cs.valueCounts("category").rowCount },
            kotlin = { k["category"].valueCounts().rowsCount() })
        assertEquals(k["category"].valueCounts().rowsCount(), cs.valueCounts("category").rowCount)
        compare("pivot counts category × qty", warmup = 2, runs = 5,
            store = { cs.groupBy("category").pivotCounts("qty").rowCount },
            kotlin = { k.groupBy("category").pivotCounts("qty").rowsCount() })

        // more operations that both have
        val halfLookup = lookupNames.take(categories / 2)
        val halfStore = columnStoreOf("category" to dataColumnOf(String::class, halfLookup))
        val halfKotlin = dataFrameOf(DataColumn.createValueColumn("category", halfLookup))
        compare("left join on category, sum a joined column", warmup = 2, runs = 5,
            store = { cs.leftJoin(lookupStore, "category").sum("weight") },
            kotlin = { k.leftJoin(lookupKotlin, "category")["weight"].cast<Double>().sum() })
        compare("semi join (filterJoin) on half the categories", warmup = 2, runs = 5,
            store = { cs.filterJoin(halfStore, "category").rowCount },
            kotlin = { k.filterJoin(halfKotlin, "category").rowsCount() })
        assertEquals(k.filterJoin(halfKotlin, "category").rowsCount(), cs.filterJoin(halfStore, "category").rowCount)
        compare("anti join (excludeJoin) on half the categories", warmup = 2, runs = 5,
            store = { cs.excludeJoin(halfStore, "category").rowCount },
            kotlin = { k.excludeJoin(halfKotlin, "category").rowsCount() })

        // a join on a condition tries every pair: a hundredth of the rows against a hundred ranges
        val few = rows / 100
        val fewStore = cs.take(few).toColumnStore()
        val fewKotlin = k.take(few)
        val bandsStore = columnStoreOf("lo" to DoubleColumn(DoubleArray(100) { it / 100.0 }), "hi" to DoubleColumn(DoubleArray(100) { (it + 1) / 100.0 }), "band" to IntColumn(IntArray(100) { it }))
        val bandsKotlin = dataFrameOf(
            DataColumn.createValueColumn("lo", List(100) { it / 100.0 }),
            DataColumn.createValueColumn("hi", List(100) { (it + 1) / 100.0 }),
            DataColumn.createValueColumn("band", List(100) { it }),
        )
        // MOLAP's range join (joinWhere, as Polars' join_where), and its join on a lambda as Kotlin DataFrame's
        compare("join with a condition ($few rows × 100 ranges)", warmup = 2, runs = 5,
            store = { fewStore.joinWhere(bandsStore) { "value" ge "lo"; "value" lt "hi" }.rowCount },
            kotlin = { fewKotlin.innerJoinWith(bandsKotlin) { (it["value"] as Double) >= (right["lo"] as Double) && (it["value"] as Double) < (right["hi"] as Double) }.rowsCount() })
        compare("join with a condition ($few rows × 100 ranges, lambda)", warmup = 2, runs = 5,
            store = { fewStore.joinWith(bandsStore) { r, b -> r.double("value") >= b.double("lo") && r.double("value") < b.double("hi") }.rowCount },
            kotlin = { fewKotlin.innerJoinWith(bandsKotlin) { (it["value"] as Double) >= (right["lo"] as Double) && (it["value"] as Double) < (right["hi"] as Double) }.rowsCount() })
        assertEquals(few, fewStore.joinWith(bandsStore) { r, b -> r.double("value") >= b.double("lo") && r.double("value") < b.double("hi") }.rowCount)
        assertEquals(
            fewStore.joinWith(bandsStore) { r, b -> r.double("value") >= b.double("lo") && r.double("value") < b.double("hi") }.readValues("band").toList(),
            fewStore.joinWhere(bandsStore) { "value" ge "lo"; "value" lt "hi" }.readValues("band").toList(),
        )
        assertEquals(few, fewKotlin.innerJoinWith(bandsKotlin) { (it["value"] as Double) >= (right["lo"] as Double) && (it["value"] as Double) < (right["hi"] as Double) }.rowsCount())

        compare("sort by category ascending, value descending", warmup = 2, runs = 5,
            store = { cs.sortBy { "category".asc() and "value".desc() }.let { it.getRowKey(0); it.rowCount } },
            kotlin = { k.sortBy { "category"<String>() and "value"<Double>().reversed() }.rowsCount() })
        assertEquals(
            k.sortBy { "category"<String>() and "value"<Double>().reversed() }["id"].toList(),
            cs.sortBy { "category".asc() and "value".desc() }.readValues("id").toList(),
        )

        // MOLAP's condition on the doubles (whereDouble, as Polars' when/then), and on a row and a boxed value
        compare("update where value > 0.5, sum it", warmup = 2, runs = 5,
            store = { cs.update("value").whereDouble { it > 0.5 }.withValue(0.0).sum("value") },
            kotlin = { k.update("value").where { (it as Double) > 0.5 }.with { 0.0 }["value"].cast<Double>().sum() })
        compare("update where value > 0.5 (lambda of the row and value), sum it", warmup = 2, runs = 5,
            store = { cs.update("value").where { _, v -> (v as Double) > 0.5 }.withValue(0.0).sum("value") },
            kotlin = { k.update("value").where { (it as Double) > 0.5 }.with { 0.0 }["value"].cast<Double>().sum() })
        assertEquals(
            k.update("value").where { (it as Double) > 0.5 }.with { 0.0 }["value"].cast<Double>().sum(),
            cs.update("value").whereDouble { it > 0.5 }.withValue(0.0).sum("value"),
            1e-6,
        )
        assertEquals(cs.update("value").where { _, v -> (v as Double) > 0.5 }.withValue(0.0).sum("value"), cs.update("value").whereDouble { it > 0.5 }.withValue(0.0).sum("value"), 1e-6)
        compare("convert qty to Double, sum it", warmup = 2, runs = 5,
            store = { cs.convert("qty").to<Double>().sum("qty") },
            kotlin = { k.convert("qty").to<Double>()["qty"].cast<Double>().sum() })
        compare("gather value and qty into rows", warmup = 2, runs = 5,
            store = { cs.gather("value", "qty", key = "key", value = "v").rowCount },
            kotlin = { k.gather("value", "qty").into("key", "v").rowsCount() })
        assertEquals(2 * rows, cs.gather("value", "qty", key = "key", value = "v").rowCount)

        compare("median of a column", warmup = 2, runs = 5,
            store = { freshStore().median("value") },
            kotlin = { freshColumn().median() })
        assertEquals(freshColumn().median(), freshStore().median("value")!!, 1e-12)
        compare("standard deviation of a column", warmup = 2, runs = 5,
            store = { freshStore().std("value") },
            kotlin = { freshColumn().std() })
        assertEquals(freshColumn().std(), freshStore().std("value"), 1e-9)
        compare("group by category: median value", warmup = 2, runs = 5,
            store = { cs.groupBy("category").median("value").rowCount },
            kotlin = { k.groupBy("category").median("value").rowsCount() })
        compare("group by category: std value", warmup = 2, runs = 5,
            store = { cs.groupBy("category").std("value").rowCount },
            kotlin = { k.groupBy("category").std("value").rowsCount() })
        compare("group by category: first row of each", warmup = 2, runs = 5,
            store = { cs.groupBy("category").first().toColumnStore().rowCount },
            kotlin = { k.groupBy("category").first().concat().rowsCount() })
        compare("group by category: row of the smallest value", warmup = 2, runs = 5,
            store = { cs.groupBy("category").minBy("value").toColumnStore().rowCount },
            kotlin = { k.groupBy("category").minBy("value").concat().rowsCount() })
        assertEquals(
            k.groupBy("category").minBy("value").concat()["id"].toList(),
            cs.groupBy("category").minBy("value").readValues("id").toList(),
        )
        compare("pivot matches category × qty", warmup = 2, runs = 5,
            store = { cs.groupBy("category").pivotMatches("qty").rowCount },
            kotlin = { k.groupBy("category").pivotMatches("qty").rowsCount() })

        // added with Kotlin DataFrame 1.0: the rows sorted within their groups (its sortBy of groups since 1.0), the
        // statistics of a row across columns
        compare("group by category: sort within, first row", warmup = 2, runs = 5,
            store = { cs.groupBy("category").sortByDescending("value").first().toColumnStore().rowCount },
            kotlin = { k.groupBy("category").sortByDesc("value").first().concat().rowsCount() })
        assertEquals(
            k.groupBy("category").sortByDesc("value").first().concat()["id"].toList(),
            cs.groupBy("category").sortByDescending("value").first().readValues("id").toList(),
        )
        assertEquals(
            cs.groupBy("category").maxBy("value").readValues("id").toList(),
            cs.groupBy("category").sortByDescending("value").first().readValues("id").toList(),
        )
        // rowSum of every numeric column of the row, the two selected first (MOLAP's rowSum can also name them): a
        // column at a time (as Polars' sum_horizontal), and in a row lambda (as Kotlin DataFrame's)
        compare("sum across value and qty per row (rowSum)", warmup = 2, runs = 5,
            store = { cs.rowSum("total", "value", "qty").sum("total") },
            kotlin = { k.select("value", "qty").add("total") { rowSum().toDouble() }["total"].cast<Double>().sum() })
        compare("sum across value and qty per row (rowSum in a row lambda)", warmup = 2, runs = 5,
            store = { cs.select("value", "qty").add("total") { it.rowSum() }.sum("total") },
            kotlin = { k.select("value", "qty").add("total") { rowSum().toDouble() }["total"].cast<Double>().sum() })
        assertEquals(cs.select("value", "qty").add("total") { it.rowSum() }.sum("total"), cs.rowSum("total", "value", "qty").sum("total"), 1e-6)
        assertEquals(
            k.select("value", "qty").add("total") { rowSum().toDouble() }["total"].cast<Double>().sum(),
            cs.select("value", "qty").add("total") { it.rowSum() }.sum("total"),
            1e-6,
        )

        compare("cumulative sum of value", warmup = 2, runs = 5,
            store = { cs.cumSum("value", "cum").sum("cum") },
            kotlin = { k.cumSum("value")["value"].cast<Double>().sum() })
        compare("correlation of value and qty", warmup = 2, runs = 5,
            store = { cs.corr("value", "qty").rowCount },
            kotlin = { k.corr("value", "qty").withItself().rowsCount() })
        compare("shuffle, then copy", warmup = 2, runs = 5,
            store = { cs.shuffle(1).toColumnStore().rowCount },
            kotlin = { k.shuffle(Random(1)).rowsCount() })
        compare("concat with itself, then copy", warmup = 2, runs = 5,
            store = { cs.concat(cs).toColumnStore().rowCount },
            kotlin = { k.concat(k).rowsCount() })

        val textRows = minOf(rows, 200_000)
        val texts = records.take(textRows).map { it.value.toString() }
        val textsStore = columnStoreOf("value" to dataColumnOf(String::class, texts))
        val textsKotlin = dataFrameOf(DataColumn.createValueColumn("value", texts))
        compare("parse $textRows decimals from strings", warmup = 2, runs = 5,
            store = { textsStore.parse().getColumnClass("value") },
            kotlin = { textsKotlin.parse()["value"].type() })
        assertEquals(Double::class, textsStore.parse().getColumnClass("value"))

        // a cell changed, then what depends on it read again: MOLAP's views follow, Kotlin DataFrame computes again
        val editable = MutableColumnStoreDataFrame(cs)
        val filtered = editable.filterDouble("value") { it > 0.5 }
        val groupedView = filtered.groupBy("category").sum("value")
        val sorted = filtered.sortBy("value")
        var edits = 0
        compare("edit a cell, read filter + group + sort again", warmup = 2, runs = 5,
            store = { editable.setValueAt(edits % rows, "value", (edits++ % 100) / 100.0); groupedView.rowCount + sorted.getRowKey(0) },
            kotlin = {
                val changed = k.update("value").at(edits % rows).with { (edits++ % 100) / 100.0 }
                val f = changed.filter { "value"<Double>() > 0.5 }
                f.groupBy("category").sum("value").rowsCount() + f.sortBy("value").rowsCount()
            })

        val csvRows = minOf(rows, 200_000)
        val csv = buildString {
            append("id,category,value,qty\n")
            for (i in 0 until csvRows) records[i].let { append(it.id).append(',').append(it.category).append(',').append(it.value).append(',').append(it.qty).append('\n') }
        }
        compare("parse CSV ($csvRows rows, ${csv.length shr 20} MB)", warmup = 2, runs = 5,
            store = { ColumnStoreDataFrame.readCsv(csv).rowCount },
            kotlin = { KDataFrame.readCsvStr(csv).rowsCount() })
        assertEquals(csvRows, ColumnStoreDataFrame.readCsv(csv).rowCount)
        assertEquals(Double::class, ColumnStoreDataFrame.readCsv(csv).getColumnClass("value"))
        assertEquals(Int::class, ColumnStoreDataFrame.readCsv(csv).getColumnClass("qty"))

        val csvStore = ColumnStoreDataFrame.readCsv(csv)
        val csvKotlin = KDataFrame.readCsvStr(csv)
        compare("write CSV ($csvRows rows)", warmup = 2, runs = 5,
            store = { csvStore.toCsv().length },
            kotlin = { csvKotlin.toCsvStr().length })
        compare("write JSON ($csvRows rows)", warmup = 2, runs = 5,
            store = { csvStore.toJson().length },
            kotlin = { csvKotlin.toJson().length })

        // Parquet: every library reads the same file, the whole data set written by pyarrow (Snappy, its defaults:
        // python_benchmark.py parquet, which run.sh runs first), and writes the whole data set with Snappy in memory.
        // Kotlin DataFrame reads through Apache Arrow's dataset library (C++, JNI) and has no Parquet writer.
        val parquet = out?.let { java.io.File(it, "dataset.parquet") }?.takeIf { it.exists() }
        if (parquet == null) println("No dataset.parquet in DATAFRAME_BENCHMARK_OUT (python_benchmark.py parquet): Parquet left out")
        else {
            val valueSum = cs.sum("value")
            compare("read Parquet ($rows rows)", warmup = 2, runs = 5,
                store = { DataFrame.readParquet(parquet).rowCount },
                kotlin = { KDataFrame.readParquet(parquet).rowsCount() })
            val read = DataFrame.readParquet(parquet)
            assertEquals(rows, read.rowCount)
            assertEquals(valueSum, read.sum("value"), 1e-6)
            assertEquals(rows, KDataFrame.readParquet(parquet).rowsCount())
            val snappy = ParquetOptions(codec = Codec.SNAPPY)
            compare("write Parquet ($rows rows)", warmup = 2, runs = 5,
                store = { ByteArraySink().also { cs.writeParquet(it, snappy) }.toByteArray().size },
                kotlin = null)
            val written = ByteArraySink().also { cs.writeParquet(it, snappy) }.toByteArray()
            val back = DataFrame.readParquet(java.io.ByteArrayInputStream(written))
            assertEquals(rows, back.rowCount)
            assertEquals(valueSum, back.sum("value"), 1e-6)
            // read back by pyarrow in python_benchmark.py tabular
            java.io.File(out, "molap-written.parquet").writeBytes(written)
        }

        // a key of many distinct values (about half as many as rows): the dictionaries no longer help
        val random = Random(7)
        val users = List(rows) { "user-${random.nextInt(rows / 2)}" }
        val wide = columnStoreOf("user" to dataColumnOf(String::class, users), "value" to DoubleColumn(DoubleArray(rows) { records[it].value }))
        val wideKotlin = dataFrameOf(DataColumn.createValueColumn("user", users), DataColumn.createValueColumn("value", records.map { it.value }))
        val someUsers = (0 until rows / 10).map { "user-$it" }
        val lookupUsers = columnStoreOf("user" to dataColumnOf(String::class, someUsers), "w" to DoubleColumn(DoubleArray(someUsers.size) { 1.0 }))
        val lookupUsersKotlin = dataFrameOf(DataColumn.createValueColumn("user", someUsers), DataColumn.createValueColumn("w", List(someUsers.size) { 1.0 }))
        compare("many keys: group by user, sum value", warmup = 2, runs = 5,
            store = { wide.groupBy("user").sum("value").rowCount },
            kotlin = { wideKotlin.groupBy("user").sum("value").rowsCount() })
        assertEquals(wideKotlin.groupBy("user").sum("value").rowsCount(), wide.groupBy("user").sum("value").rowCount)
        compare("many keys: distinct users", warmup = 2, runs = 5,
            store = { wide.distinct("user").rowCount },
            kotlin = { wideKotlin.distinctBy("user").rowsCount() })
        compare("many keys: sort by user", warmup = 2, runs = 5,
            store = { wide.sortBy("user").let { it.getRowKey(0); it.rowCount } },
            kotlin = { wideKotlin.sortBy("user").rowsCount() })
        compare("many keys: inner join on user", warmup = 2, runs = 5,
            store = { wide.innerJoin(lookupUsers, "user").sum("w") },
            kotlin = { wideKotlin.innerJoin(lookupUsersKotlin, "user")["w"].cast<Double>().sum() })
        assertEquals(wideKotlin.innerJoin(lookupUsersKotlin, "user").rowsCount(), wide.innerJoin(lookupUsers, "user").rowCount)

        println()
        println("| Operation | MOLAP legacy (ms) | MOLAP column store (ms) | Kotlin DataFrame (ms) | KDF / column store |")
        println("|---|---:|---:|---:|---:|")
        for (r in results) {
            println(String.format("| %s | %s | %.2f | %.2f | %.2f× |", r.name, if (r.legacy.isNaN()) "—" else String.format("%.2f", r.legacy), r.store, r.kotlin, r.kotlin / r.store))
        }
        println(String.format("| retained heap (MB) | %d | %d | %d | |", mMem shr 20, csMem shr 20, kMem shr 20))
        out?.let { writeResults(it, Triple(mMem shr 20, csMem shr 20, kMem shr 20)) }
    }
}
