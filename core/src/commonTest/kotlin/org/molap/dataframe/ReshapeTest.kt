/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Reshaping, column and row operations, construction. */
class ReshapeTest {
    private fun sales(): ColumnStoreDataFrame<Int, String> = dataFrameOf("city", "year", "amount")(
        "Zurich", 2024, 10.0,
        "Bern", 2024, 4.0,
        "Zurich", 2025, 12.0,
        "Zurich", 2025, 3.0,
        "Basel", 2025, null,
    )

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    @Test
    fun construction() {
        val df = sales()
        assertEquals(listOf("city", "year", "amount"), df.columns().toList())
        assertEquals(String::class, df.getColumnClass("city"))
        assertEquals(Int::class, df.getColumnClass("year"))
        // in JavaScript the amounts, without fraction, are not told apart from integers
        assertEquals(if (numbersAlike) Int::class else Double::class, df.getColumnClass("amount"))
        assertEquals(Double::class, dataFrameOf("x")(1.5, 2.0).getColumnClass("x"))
        assertEquals(Double::class, dataFrameOf("x")(1, 2.5).getColumnClass("x"))
        assertEquals(Any::class, dataFrameOf("x")(1, "a").getColumnClass("x"))
    }

    /** The values that a column is read as, an array, make a column of them, not one of two cells. */
    @Test
    fun aColumnOfTheValuesRead() {
        val df = sales()
        for (name in df.columns()) {
            val type = df.getColumnClass(name)
            val column = dataColumnOf(type, df.readValues(name))
            assertEquals(type, column.type)
            assertEquals(values(df, name), (0 until column.size).map { column[it] })
            assertEquals(dataColumnOf(type, values(df, name))::class, column::class)
        }
        val texts = arrayOf<String?>("a", null)
        assertEquals(listOf("a", null), dataColumnOf(String::class, texts).let { column -> (0 until column.size).map { column[it] } })
        assertEquals(listOf<Any?>("a", null), dataColumnOf(*texts).let { column -> (0 until column.size).map { column[it] } })
    }

    @Test
    fun pivots() {
        val byCity = sales().groupBy("city").pivot("year").sum("amount")
        assertEquals(listOf("city", "2024", "2025"), byCity.columns().toList())
        assertEquals(listOf(10.0, 4.0, null), values(byCity, "2024"))
        assertEquals(listOf(15.0, null, 0.0), values(byCity, "2025"))
        val counts = sales().groupBy("city").pivotCounts("year")
        assertEquals(listOf(1, 1, 0), values(counts, "2024"))
        assertEquals(listOf(2, 0, 1), values(counts, "2025"))
        assertEquals(listOf(2), values(sales().pivotCounts("year"), "2024"))
        assertEquals(listOf(7.5, null, null), values(sales().groupBy("city").pivot("year").mean("amount"), "2025"))
        assertEquals(listOf(3.0, null, null), values(sales().groupBy("city").pivot("year").min("amount"), "2025"))
    }

    @Test
    fun gatherExplodeImplode() {
        val wide = dataFrameOf("id", "a", "b")(1, 10, 20, 2, 30, null)
        val long = wide.gather("a", "b", key = "key", value = "value")
        assertEquals(listOf("id", "key", "value"), long.columns().toList())
        assertEquals(listOf(1, 1, 2, 2), values(long, "id"))
        assertEquals(listOf("a", "b", "a", "b"), values(long, "key"))
        assertEquals(listOf(10, 20, 30, null), values(long, "value"))
        assertEquals(3, wide.gather("a", "b", key = "key", value = "value", dropNulls = true).rowCount)

        val lists = columnStoreOf("id" to intColumnOf(1, 2, 3), "tags" to dataColumnOf(List::class, listOf(listOf("x", "y"), emptyList<String>(), listOf("z"))))
        val exploded = lists.explode("tags")
        assertEquals(listOf(1, 1, 3), values(exploded, "id"))
        assertEquals(listOf("x", "y", "z"), values(exploded, "tags"))
        assertEquals(4, lists.explode("tags", dropEmpty = false).rowCount)
        val imploded = exploded.implode("tags")
        assertEquals(listOf(1, 3), values(imploded, "id"))
        assertEquals(listOf(listOf("x", "y"), listOf("z")), values(imploded, "tags"))
    }

    @Test
    fun splitMergeTranspose() {
        val people = dataFrameOf("name", "age")("Ada Lovelace", 36, "Alan Turing", 41, null, 1)
        val split = people.split("name", " ", "first", "last")
        assertEquals(listOf("first", "last", "age"), split.columns().toList())
        assertEquals(listOf("Ada", "Alan", null), values(split, "first"))
        assertEquals(listOf("Lovelace", "Turing", null), values(split, "last"))
        val merged = split.merge("first", "last", into = "name")
        assertEquals(listOf("name", "age"), merged.columns().toList())
        assertEquals(listOf("Ada, Lovelace", "Alan, Turing", ""), values(merged, "name"))
        val t = people.transpose()
        assertEquals(listOf("name", "age"), t.rows().toList())
        assertEquals(listOf(0, 1, 2), t.columns().toList())
        assertEquals("Alan Turing", t.getValueAt("name", 1))
    }

    @Test
    fun reshapingFollowsChanges() {
        val source = MutableColumnStoreDataFrame(sales())
        val pivot = source.groupBy("city").pivot("year").sum("amount")
        assertEquals(10.0, pivot.getValueAt(0, "2024"))
        source.setValueAt(0, "amount", 1.0)
        assertEquals(1.0, pivot.getValueAt(0, "2024"))
    }

    @Test
    fun columns() {
        val df = sales()
        assertEquals(listOf("amount", "city", "year"), df.moveToStart("amount").columns().toList())
        assertEquals(listOf("year", "amount", "city"), df.moveToEnd("city").columns().toList())
        assertEquals(listOf("city", "amount", "year"), df.move("amount", to = 1).columns().toList())
        assertEquals(listOf("year", "city", "amount"), df.moveAfter("city", after = "year").columns().toList())
        assertEquals(listOf("amount", "city", "year"), df.sortColumnsByName().columns().toList())
        assertEquals(listOf("year", "city", "amount"), df.sortColumnsByName(descending = true).columns().toList())
        assertEquals(listOf("CITY", "YEAR", "AMOUNT"), df.rename { it.uppercase() }.columns().toList())
        val inserted = df.insert("next", at = 1) { (it["year"] as Int) + 1 }
        assertEquals(listOf("city", "next", "year", "amount"), inserted.columns().toList())
        assertEquals(listOf(2025, 2025, 2026, 2026, 2026), values(inserted, "next"))
        val added = df.add {
            column("double") { (it["amount"] as Double?)?.times(2) }
            column("label") { "${it["city"]}/${it["year"]}" }
        }
        assertEquals(listOf("city", "year", "amount", "double", "label"), added.columns().toList())
        assertEquals(Double::class, added.getColumnClass("double"))
        assertEquals("Bern/2024", added.getValueAt(1, "label"))
    }

    @Test
    fun rows() {
        val df = columnStoreOf("i" to IntColumn(IntArray(100) { it }))
        val shuffled = values(df.shuffle(7), "i")
        assertEquals((0 until 100).toList(), shuffled.map { it as Int }.sorted())
        assertTrue(shuffled != (0 until 100).toList())
        assertEquals(shuffled, values(df.shuffle(7), "i"))
        val sample = values(df.sample(10, seed = 3), "i")
        assertEquals(10, sample.toSet().size)
        assertEquals(100, df.sample(1000).rowCount)
        val chunks = df.chunked(30)
        assertEquals(listOf(30, 30, 30, 10), chunks.map { it.rowCount })
        assertEquals(listOf(90, 99), values(chunks[3], "i").let { listOf(it.first(), it.last()) })
    }

    /** NaN is no smallest or largest number of a cell, wherever it is, unless there is no other; infinities are. */
    @Test
    fun smallestAndLargestOfCellsWithNaN() {
        val nan = Double.NaN
        val cells = listOf(listOf(nan, 1.0, 3.0), listOf(3.0, 1.0, nan), listOf(nan, null, nan), listOf(null, null, null),
            listOf(nan, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY), listOf(Double.NEGATIVE_INFINITY, nan, Double.NEGATIVE_INFINITY))
        val rows = cells.flatMapIndexed { c, values -> values.map { c to it } }
        val df = columnStoreOf("g" to dataColumnOf(Int::class, rows.map { 0 }), "c" to dataColumnOf(String::class, rows.map { "c${it.first}" }), "v" to dataColumnOf(Double::class, rows.map { it.second }))
        val names = cells.indices.map { "c$it" }
        val smallest = df.groupBy("g").pivot("c").min("v")
        val largest = df.groupBy("g").pivot("c").max("v")
        assertEquals(listOf(1.0, 1.0, nan, null, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY), names.map { smallest.readValues(it)[0] })
        assertEquals(listOf(3.0, 3.0, nan, null, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY), names.map { largest.readValues(it)[0] })
    }
}

class HtmlTest {
    @Test
    fun rendersATable() {
        val html = dataFrameOf("name", "price")("<a>", 1.5, "b", null, "c", 2.0).toHtml(maxRows = 2)
        assertTrue("<th" in html && "price" in html && "Double" in html)
        assertTrue("&lt;a&gt;" in html && "<a>" !in html)
        assertTrue("text-align:right\">1.5" in html)
        assertTrue(">null<" in html)
        assertTrue("2 of 3 rows" in html)
    }
}
