/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.collection.UniversalComparator
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The operations read through the columns held in memory (ColumnSlice: sort, distinct, joins, groupBy, statistics)
 * give the same results as when read cell by cell, from a column store, from the views made of it, and from data frames
 * that hold no columns (SimpleDataFrame, ListDataFrame).
 */
class ColumnarOperationsTest {
    private fun sample(): ColumnStoreDataFrame<Int, String> =
        ColumnStoreBuilder("name" to String::class, "city" to String::class, "price" to Double::class, "count" to Int::class)
            .addRow("a", "Zurich", 3.0, 1)
            .addRow("b", "Bern", null, 2)
            .addRow("c", "Zurich", 1.0, null)
            .addRow("d", "Basel", 2.0, 4)
            .addRow("a", "Zurich", 3.0, 1)
            .build()

    /** The same values, held row by row (no ColumnSlice). */
    private fun <C> rowWise(df: DataFrame<Int, C, *>): DataFrame<Int, C, Any?> {
        val columns = df.columns().toList()
        val rows = (0 until df.rowCount).map { r -> columns.map { df.getValueAt(df.getRowKey(r), it) } }
        return object : AbstractDataFrame<Int, C, Any?>() {
            override val rowIndex = org.molap.index.IntegerRangeUniqueIndex(0, rows.size - 1)
            override val columnIndex = df.columnIndex
            override fun getRowClass(row: Int) = null
            override fun getColumnClass(column: C) = df.getColumnClass(column)
            override fun getValueAt(row: Int, column: C): Any? = rows[row][columns.indexOf(column)]
        }
    }

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    @Test
    fun slicesThroughViews() {
        val df = sample()
        assertNotNull(df.columnSlice("price"))
        val view = df.filter { it["city"] == "Zurich" }.sortBy("price").select("price", "name").rename("price" to "p")
        val slice = assertNotNull(view.columnSlice("p"))
        assertEquals(listOf(1.0, 3.0, 3.0), (0 until slice.size).map { slice[it] })
        assertEquals(listOf("c", "a", "a"), values(view, "name"))
        assertEquals(listOf(1, 1, 1, 1, 1), values(df.add("x") { 1 }, "x"))
        assertNotNull(df.add("x") { 1 }.columnSlice("price"))
    }

    @Test
    fun statistics() {
        val df = sample()
        assertEquals(9.0, df.sum("price"))
        assertEquals(2.25, df.mean("price"))
        assertEquals(1.0, df.min("price"))
        assertEquals(3.0, df.max("price"))
        assertEquals(2.5, df.median("price"))
        assertEquals(8.0, df.sum("count"))
        assertEquals(9.0, df.getColumn("price")!!.sum())
        val rows = rowWise(df)
        assertEquals(df.mean("price"), rows.mean("price"))
        assertEquals(df.std("price"), rows.std("price"), 1e-12)
        assertTrue(df.filter { false }.mean("price").isNaN())
        assertNull(df.filter { false }.min("price"))
    }

    /**
     * The statistics of the finite numbers (the range of an axis, a scale or a color map): NaN and infinities left out,
     * which min and max are not; the same from a column store, a view of it and values held row by row.
     */
    @Test
    fun columnStatistics() {
        val df = ColumnStoreBuilder("x" to Double::class, "n" to Int::class, "s" to String::class, "o" to Any::class)
            .addRow(3.0, 7, "a", 2)
            .addRow(Double.NaN, null, "b", "two")
            .addRow(Double.NEGATIVE_INFINITY, 1, null, 5.5)
            .addRow(1.0, 4, "c", null)
            .addRow(Double.POSITIVE_INFINITY, 2, "d", Float.NaN)
            .addRow(null, 9, "e", 3L)
            .build()
        fun check(frame: DataFrame<*, String, *>) {
            val x = frame.columnStatistics("x")
            assertEquals(1.0, x.min)
            assertEquals(3.0, x.max)
            assertEquals(4.0, x.sum)
            assertEquals(2L, x.count)
            assertEquals(2.0, x.mean)
            val n = frame.columnStatistics("n")
            assertEquals(1.0, n.min)
            assertEquals(9.0, n.max)
            assertEquals(23.0, n.sum)
            assertEquals(5L, n.count)
            // No numbers: no range
            val s = frame.columnStatistics("s")
            assertNull(s.min)
            assertNull(s.max)
            assertEquals(0L, s.count)
            assertTrue(s.mean.isNaN())
            // Objects: their numbers only, whatever their class
            val o = frame.columnStatistics("o")
            assertEquals(2.0, o.min)
            assertEquals(5.5, o.max)
            assertEquals(10.5, o.sum)
            assertEquals(3L, o.count)
        }
        check(df)
        check(rowWise(df))
        check(df.select("x", "n", "s", "o"))
        // A view of some of the rows (a slice with addresses), as the same rows held row by row
        val view = df.filter { it["n"] != 9 }.sortBy("n")
        for (column in listOf("x", "n", "o")) {
            val a = view.columnStatistics(column)
            val b = rowWise(view).columnStatistics(column)
            assertEquals(listOf(b.min, b.max, b.sum, b.count), listOf(a.min, a.max, a.sum, a.count), column)
        }
        assertEquals(7.0, view.columnStatistics("n").max)
        // min and max as Kotlin DataFrame: NaN if a value is, the infinities in
        assertTrue(df.min("x")!!.isNaN())
        assertEquals(Double.NEGATIVE_INFINITY, df.filter { (it["x"] as Double?)?.isNaN() == false }.min("x"))
        // No rows: no range
        assertNull(df.filter { false }.columnStatistics("x").min)
    }

    @Test
    fun filterByColumn() {
        val df = sample()
        assertEquals(listOf(0, 4), df.filterDouble("price") { it > 2.5 }.rows().toList())
        assertEquals(listOf(0, 2, 4), df.filterBy("city") { it == "Zurich" }.rows().toList())
        assertEquals(listOf(4), df.filterBy("city") { it == "Zurich" }.filterDouble("price") { it > 2.0 }.drop(1).rows().toList())
    }

    @Test
    fun groupBy() {
        val df = sample()
        val sums = df.groupBy("city").sum("price", "count")
        assertEquals(listOf("city", "price", "count"), sums.columns().toList())
        assertEquals(listOf("Zurich", "Bern", "Basel"), values(sums, "city"))
        assertEquals(listOf(7.0, 0.0, 2.0), values(sums, "price"))
        assertEquals(listOf(2L, 2L, 4L), values(sums, "count"))

        val all = df.groupBy("city", "name").aggregate {
            count("n")
            mean("price", into = "mean")
            min("price", into = "min")
            max("count", into = "max")
            median("price", into = "median")
            first("count", into = "first")
            countDistinct("price", into = "distinct")
        }
        assertEquals(listOf("Zurich", "Bern", "Zurich", "Basel"), values(all, "city"))
        assertEquals(listOf("a", "b", "c", "d"), values(all, "name"))
        assertEquals(listOf(2, 1, 1, 1), values(all, "n"))
        assertEquals(listOf(3.0, Double.NaN, 1.0, 2.0), values(all, "mean"))
        assertEquals(listOf(3.0, null, 1.0, 2.0), values(all, "min"))
        assertEquals(listOf(1, 2, null, 4), values(all, "max"))
        assertEquals(listOf(3.0, null, 1.0, 2.0), values(all, "median"))
        assertEquals(listOf(1, 2, null, 4), values(all, "first"))
        assertEquals(listOf(1, 1, 1, 1), values(all, "distinct"))
        assertEquals(listOf(2, 1, 1, 1), values(df.groupBy("price").count(), "count"))

        // the same from values held row by row
        val rows = rowWise(df)
        for (column in listOf("city", "price", "count")) {
            assertEquals(values(df.groupBy(column).count("n"), column), values(rows.groupBy(column).count("n"), column))
            assertEquals(values(df.groupBy(column).count("n"), "n"), values(rows.groupBy(column).count("n"), "n"))
        }
    }

    @Test
    fun groupByFollowsChanges() {
        val source = AppendableDataFrame(listOf("k" to String::class, "v" to Int::class))
        source.append(listOf(listOf("x", 1), listOf("y", 2)))
        val sums = source.groupBy("k").sum("v")
        assertEquals(listOf(1L, 2L), values(sums, "v"))
        source.append(listOf(listOf("x", 5)))
        assertEquals(listOf(6L, 2L), values(sums, "v"))
    }

    @Test
    fun distinctOfEveryKind() {
        val df = sample()
        assertEquals(listOf(0, 1, 2, 3), df.distinct().rows().toList())
        assertEquals(listOf(0, 1, 2, 3), rowWise(df).distinct().rows().toList())
        assertEquals(listOf(0, 1, 2, 3), df.distinct("price").rows().toList())
        assertEquals(listOf(0, 1, 2, 3), df.distinct("count").rows().toList())
    }

    /** The columnar sort orders as a stable sort by the values compared one by one, of many kinds of columns. */
    @Test
    fun sortsAsComparingValues() {
        val random = Random(7)
        val n = 500
        val df = columnStoreOf(
            "d" to dataColumnOf(Double::class, List(n) { if (random.nextInt(10) == 0) null else random.nextInt(20) / 4.0 }),
            "i" to dataColumnOf(Int::class, List(n) { if (random.nextInt(10) == 0) null else random.nextInt(-5, 5) }),
            "s" to dataColumnOf(String::class, List(n) { if (random.nextInt(10) == 0) null else "v${random.nextInt(30)}" }),
            "b" to dataColumnOf(Boolean::class, List(n) { random.nextBoolean() }),
            "o" to dataColumnOf(Any::class, List(n) { if (random.nextBoolean()) random.nextInt(3) else random.nextDouble() }),
        )
        val comparator = UniversalComparator()
        fun expected(columns: List<String>, descending: Boolean, nullsFirst: Boolean): List<Int> =
            (0 until n).sortedWith { a, b ->
                for (c in columns) {
                    val x = df.getValueAt(a, c)
                    val y = df.getValueAt(b, c)
                    val r = when {
                        x == null && y == null -> 0
                        x == null -> if (nullsFirst) -1 else 1
                        y == null -> if (nullsFirst) 1 else -1
                        descending -> comparator.compare(y, x)
                        else -> comparator.compare(x, y)
                    }
                    if (r != 0) return@sortedWith r
                }
                0
            }
        for (columns in listOf(listOf("d"), listOf("i"), listOf("s"), listOf("b"), listOf("o"), listOf("s", "d"), listOf("b", "i", "s"))) {
            val c = columns.toTypedArray()
            assertEquals(expected(columns, false, false), df.sortBy(*c).rows().toList(), "$columns")
            assertEquals(expected(columns, true, false), df.sortByDescending(*c).rows().toList(), "$columns descending")
            assertEquals(expected(columns, false, false), rowWise(df).sortBy(*c).rows().toList(), "$columns row-wise")
            // the sort of the Java MOLAP: nulls first ascending, last descending
            assertEquals(expected(columns, false, true), df.orderRows(*columns.map { SingleSortKey(it, SortOrder.ASCENDING) }.toTypedArray())!!.rows().toList())
            assertEquals(expected(columns, true, false), df.orderRows(*columns.map { SingleSortKey(it, SortOrder.DESCENDING) }.toTypedArray())!!.rows().toList())
        }
        // a sort of a sorted view
        val twice = df.sortBy("s").sortByDescending("d")
        assertContentEquals(expected(listOf("d"), true, false).toIntArray(), df.sortByDescending("d").rows().toList().toIntArray())
        assertEquals(df.sortByDescending("d", "s").readValues("d").toList(), twice.readValues("d").toList())
    }

    @Test
    fun joinsReadingColumns() {
        val people = sample()
        val cantons = columnStoreOf(
            "city" to dataColumnOf("Zurich", "Bern", "Geneva", "Zurich"),
            "canton" to dataColumnOf("ZH", "BE", "GE", "ZH2"),
        )
        for (left in listOf(people, rowWise(people))) {
            val inner = left.innerJoin(cantons, "city")
            assertEquals(listOf("ZH", "ZH2", "BE", "ZH", "ZH2", "ZH", "ZH2"), values(inner, "canton"))
            val outer = left.leftJoin(cantons, "city")
            assertEquals(listOf("ZH", "ZH2", "BE", "ZH", "ZH2", null, "ZH", "ZH2"), values(outer, "canton"))
            val two = left.innerJoin(columnStoreOf("city" to dataColumnOf("Zurich"), "name" to dataColumnOf("a"), "x" to intColumnOf(7)), "city", "name")
            assertEquals(listOf(7, 7), values(two, "x"))
        }
        // the right columns of a left join null where no row matched, through the slices too
        val outer = people.leftJoin(cantons, "city")
        assertEquals(values(outer, "canton"), outer.rows().map { outer.getValueAt(it, "canton") })
        assertEquals(7.0, outer.groupBy("canton").sum("price").let { g -> values(g, "price")[0] })
    }

    @Test
    fun listToColumnStore() {
        data class P(val name: String, val age: Int, val score: Double?)
        val list = listOf(P("a", 1, 0.5), P("b", 2, null))
        val df = list.toColumnStore("name" to columnOf<P, String> { it.name }, "age" to columnOf<P, Int> { it.age }, "score" to columnOf<P, Double?> { it.score })
        assertEquals(IntColumn::class, df.dataColumn("age")::class)
        assertEquals(listOf(1, 2), values(df, "age"))
        assertEquals(listOf(0.5, null), values(df, "score"))
    }
}
