/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The joins, updates, statistics and group operations after Kotlin DataFrame's. */
class MoreOperationsTest {
    private fun people(): ColumnStoreDataFrame<Int, String> =
        ColumnStoreBuilder("name" to String::class, "city" to String::class, "price" to Double::class, "count" to Int::class)
            .addRow("a", "Zurich", 3.0, 1)
            .addRow("b", "Bern", null, 2)
            .addRow("c", "Zurich", 1.0, null)
            .addRow("d", "Basel", 2.0, 4)
            .addRow("e", null, Double.NaN, 5)
            .build()

    private fun cantons(): ColumnStoreDataFrame<Int, String> = columnStoreOf(
        "city" to dataColumnOf("Zurich", "Bern", "Geneva"),
        "canton" to dataColumnOf("ZH", "BE", "GE"),
    )

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    // ---- joins

    @Test
    fun rightAndFullJoins() {
        val right = people().rightJoin(cantons(), "city")
        assertEquals(listOf("a", "b", "c", null), values(right, "name"))
        // the key of a row of the right only is that of the right
        assertEquals(listOf("Zurich", "Bern", "Zurich", "Geneva"), values(right, "city"))
        assertEquals(listOf("ZH", "BE", "ZH", "GE"), values(right, "canton"))
        assertEquals(right.rows().map { right.getValueAt(it, "city") }, values(right, "city"))

        val full = people().fullJoin(cantons(), "city")
        assertEquals(listOf("a", "b", "c", "d", "e", null), values(full, "name"))
        assertEquals(listOf("ZH", "BE", "ZH", null, null, "GE"), values(full, "canton"))
        assertEquals(listOf("Zurich", "Bern", "Zurich", "Basel", null, "Geneva"), values(full, "city"))
    }

    @Test
    fun joinOnColumnsOfOtherNames() {
        val towns = columnStoreOf("town" to dataColumnOf("Bern", "Zurich"), "population" to intColumnOf(140, 420))
        val joined = people().join(towns, JoinType.LEFT) { "city" match "town" }
        assertEquals(listOf("name", "city", "price", "count", "population"), joined.columns().toList())
        assertEquals(listOf(420, 140, 420, null, null), values(joined, "population"))
    }

    @Test
    fun semiAndAntiJoins() {
        assertEquals(listOf("a", "b", "c"), values(people().filterJoin(cantons(), "city"), "name"))
        assertEquals(listOf("d", "e"), values(people().excludeJoin(cantons(), "city"), "name"))
    }

    // ---- updates, missing values, conversions

    @Test
    fun updatesAndFills() {
        val df = people()
        assertEquals(listOf(3.0, 0.0, 1.0, 2.0, Double.NaN), values(df.fillNulls("price").withValue(0.0), "price"))
        assertEquals(listOf(3.0, null, 1.0, 2.0, -1.0), values(df.fillNaNs("price").withValue(-1.0), "price"))
        assertEquals(listOf(3.0, 0.0, 1.0, 2.0, 0.0), values(df.fillNA("price").withZero(), "price"))
        val doubled = df.update("count").where { _, v -> v != null }.with { _, v -> (v as Int) * 2 }
        assertEquals(listOf(2, 4, null, 8, 10), values(doubled, "count"))
        assertEquals(listOf(2, 4, null, 8, 10), doubled.rows().map { doubled.getValueAt(it, "count") })
        val filled = df.fillNulls("city").with { row, _ -> "?" + row["name"] }
        assertEquals("?e", filled.getValueAt(4, "city"))
        assertEquals(listOf("a", "d"), values(df.dropNulls(), "name"))
        assertEquals(listOf("a", "b", "c", "d"), values(df.dropNaNs("price"), "name"))
        assertEquals(listOf("a", "c", "d"), values(df.dropNA("price"), "name"))
    }

    @Test
    fun conversions() {
        val df = people()
        val asText = df.convert("count").to<String>()
        assertEquals(String::class, asText.getColumnClass("count"))
        assertEquals(listOf("1", "2", null, "4", "5"), values(asText, "count"))
        assertEquals(listOf(1.0, 2.0, null, 4.0, 5.0), values(df.convert("count").to<Double>(), "count"))
        assertFailsWith<IllegalArgumentException> { values(df.convert("name").to<Int>(), "name") }
        val texts = columnStoreOf("n" to dataColumnOf("1", "2", null), "d" to dataColumnOf("1.5", "x", "2"), "b" to dataColumnOf("true", "false", "true"))
        val parsed = texts.parse()
        assertEquals(Int::class, parsed.getColumnClass("n"))
        assertEquals(listOf(1, 2, null), values(parsed, "n"))
        assertEquals(String::class, parsed.getColumnClass("d"))
        assertEquals(Boolean::class, parsed.getColumnClass("b"))
        assertEquals(listOf(true, false, true), values(parsed, "b"))
    }

    // ---- statistics

    @Test
    fun describeAndCounts() {
        val description = people().describe()
        assertEquals(listOf("name", "city", "price", "count"), values(description, "name"))
        assertEquals(listOf(5, 4, 4, 4), values(description, "count"))
        assertEquals(listOf(0, 1, 1, 1), values(description, "nulls"))
        assertEquals("Zurich", description.getValueAt(1, "top"))
        assertEquals(2, description.getValueAt(1, "freq"))
        assertEquals(3.0, description.getValueAt(3, "mean"))
        assertEquals(1.0, description.getValueAt(3, "min"))
        assertEquals(5.0, description.getValueAt(3, "max"))
        assertEquals(3.0, description.getValueAt(3, "median"))
        assertNull(description.getValueAt(0, "mean"))

        val counts = people().valueCounts("city")
        assertEquals(listOf("Zurich", "Bern", "Basel"), values(counts, "city"))
        assertEquals(listOf(2, 1, 1), values(counts, "count"))
        assertEquals(4, people().valueCounts("city", dropNull = false).rowCount)
    }

    @Test
    fun describeWithoutDistinctNumbers() {
        val random = kotlin.random.Random(7)
        val n = 50_000
        val doubles = DoubleArray(n) { if (it % 997 == 0) Double.NaN else random.nextDouble(-50.0, 50.0) }
        val frame = columnStoreOf(
            "doubles" to DoubleColumn(doubles),
            "doubles with nulls" to DoubleColumn(DoubleArray(n) { random.nextDouble() }, NullMask.of(n) { it % 10 == 0 }),
            "ints" to IntColumn(IntArray(n) { random.nextInt(-1000, 1000) }, NullMask.of(n) { it % 7 == 0 }),
            "longs" to LongColumn(LongArray(n) { random.nextLong(-1_000_000, 1_000_000) }),
            "zeros" to DoubleColumn(DoubleArray(n) { if (it % 2 == 0) 0.0 else -0.0 }),
            "category" to DataColumnBuilder(String::class, n).apply { repeat(n) { add("c${random.nextInt(30)}") } }.build(),
        )
        val filtered = frame.filterDouble("doubles with nulls") { it > 0.3 }
        for (df in listOf(frame, filtered, people(), columnStoreOf("empty" to DoubleColumn(DoubleArray(0))))) {
            val full = df.describe()
            val fast = df.describe(distinctNumbers = false)
            assertEquals(full.rowCount, fast.rowCount)
            for (row in 0 until full.rowCount) {
                val numeric = full.getValueAt(row, "type") in setOf("Double", "Int", "Long")
                for (column in listOf("name", "type", "count", "nulls", "min", "p25", "median", "p75", "max")) {
                    assertEquals(full.getValueAt(row, column), fast.getValueAt(row, column), "$column of ${full.getValueAt(row, "name")}")
                }
                for (column in listOf("mean", "std")) {
                    val a = full.getValueAt(row, column) as Double?
                    val b = fast.getValueAt(row, column) as Double?
                    if (a == null || a.isNaN()) assertEquals(a, b, "$column of ${full.getValueAt(row, "name")}")
                    else assertEquals(a, b!!, 1e-9 * maxOf(1.0, kotlin.math.abs(a)), "$column of ${full.getValueAt(row, "name")}")
                }
                for (column in listOf("unique", "top", "freq")) {
                    if (numeric) assertNull(fast.getValueAt(row, column), "$column of ${full.getValueAt(row, "name")}")
                    else assertEquals(full.getValueAt(row, column), fast.getValueAt(row, column), "$column of ${full.getValueAt(row, "name")}")
                }
            }
        }
    }

    @Test
    fun percentilesSumsRanksCorrelations() {
        val df = people()
        assertEquals(3.0, df.percentile("count", 50.0))
        assertEquals(1.75, df.percentile("count", 25.0))
        assertEquals(5.0, df.percentile("count", 100.0))
        assertEquals(listOf(1.0, 3.0, null, 7.0, 12.0), values(df.cumSum("count", "cum"), "cum"))
        assertEquals(listOf(1.0, 3.0, null, null, null), values(df.cumSum("count", "cum", skipNull = false), "cum"))
        val ranked = columnStoreOf("v" to doubleColumnOf(3.0, 1.0, 3.0, 2.0)).rank("v", "rank")
        assertEquals(listOf(3.5, 1.0, 3.5, 2.0), values(ranked, "rank"))
        val c = columnStoreOf("x" to doubleColumnOf(1.0, 2.0, 3.0, 4.0), "y" to doubleColumnOf(2.0, 4.0, 6.0, 8.0), "z" to doubleColumnOf(4.0, 3.0, 2.0, 1.0)).corr()
        assertEquals(listOf("x", "y", "z"), values(c, "column"))
        assertEquals(1.0, c.getValueAt(0, "y") as Double, 1e-12)
        assertEquals(-1.0, c.getValueAt(0, "z") as Double, 1e-12)
    }

    // ---- groups

    @Test
    fun groupsAsDataFrames() {
        val df = people()
        val byCity = df.groupBy("city")
        assertEquals(listOf("Zurich", "Bern", "Basel", null), values(byCity.keys(), "city"))
        assertEquals(listOf(2, 1, 1, 1), byCity.groups().map { it.rowCount })
        assertEquals(listOf("a", "c"), values(byCity.groups()[0], "name"))
        assertEquals(listOf("Zurich:2", "Bern:1", "Basel:1", "null:1"), byCity.map { key, group -> "${key["city"]}:${group.rowCount}" })
        assertEquals(listOf("a", "c", "b", "d", "e"), values(byCity.concat(), "name"))
        val big = byCity.filter { it.rowCount > 1 }
        assertEquals(listOf("Zurich"), values(big.keys(), "city"))
        assertEquals(listOf("Zurich", "Bern", "Basel", null), values(byCity.sortByCount().count("n"), "city"))
        val sizes = columnStoreOf("k" to dataColumnOf("x", "y", "y", "z", "y", "z")).groupBy("k").sortByCount().count("n")
        assertEquals(listOf("y", "z", "x"), values(sizes, "k"))
        assertEquals(listOf(3, 2, 1), values(sizes, "n"))
        var seen = 0
        byCity.forEach { _, group -> seen += group.rowCount }
        assertEquals(5, seen)
    }

    @Test
    fun moreAggregations() {
        val df = columnStoreOf("k" to dataColumnOf("a", "a", "a", "b"), "v" to doubleColumnOf(1.0, 2.0, 4.0, 3.0))
        val stats = df.groupBy("k").aggregate {
            percentile("v", 50.0, into = "p50")
            variance("v", into = "var")
            // as integers: a Double is written 1.0 on the JVM and in Wasm, 1 in JavaScript
            custom("names", String::class) { group -> group.readValues("v").joinToString("/") { (it as Double).toInt().toString() } }
        }
        assertEquals(listOf(2.0, 3.0), values(stats, "p50"))
        assertEquals(7.0 / 3.0, values(stats, "var")[0] as Double, 1e-12)
        assertTrue((values(stats, "var")[1] as Double).isNaN())
        assertEquals(listOf("1/2/4", "3"), values(stats, "names"))
    }
}
