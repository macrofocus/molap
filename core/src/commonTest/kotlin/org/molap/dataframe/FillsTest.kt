/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Fill strategies (forward, backward, mean, min, max), withZero keeping the class, and interpolate: as Polars 2.2. */
class FillsTest {
    private val n: Double? = null

    private fun frame() = columnStoreOf(
        "v" to dataColumnOf(Double::class, listOf(1.0, null, null, null, 2.0, null)),
        "s" to dataColumnOf(String::class, listOf("a", null, "b", null, null, "c")),
        "i" to dataColumnOf(Int::class, listOf(1, null, 4, null, null, 2)),
        "g" to dataColumnOf("x", "y", "x", "y", "x", "y"),
    )

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    @Test
    fun forwardAndBackward() {
        val df = frame()
        assertEquals(listOf<Any?>(1.0, 1.0, 1.0, 1.0, 2.0, 2.0), values(df.fillNulls("v").forward(), "v"))
        assertEquals(listOf<Any?>(1.0, 1.0, 1.0, null, 2.0, 2.0), values(df.fillNulls("v").forward(limit = 2), "v"))
        assertEquals(listOf<Any?>(1.0, 2.0, 2.0, 2.0, 2.0, null), values(df.fillNulls("v").backward(), "v"))
        assertEquals(listOf<Any?>(1.0, null, null, 2.0, 2.0, null), values(df.fillNulls("v").backward(1), "v"))
        // strings keep their dictionary, integers their class; all the columns at once
        val all = df.fillNulls().forward()
        assertEquals(listOf<Any?>("a", "a", "b", "b", "b", "c"), values(all, "s"))
        assertIs<DictionaryColumn<*>>(all.columnSlice("s")!!.column)
        assertEquals(listOf<Any?>(1, 1, 4, 4, 4, 2), values(all, "i"))
        assertEquals(Int::class, all.getColumnClass("i"))
        assertIs<IntColumn>(all.columnSlice("i")!!.column)
        // cell by cell too
        assertEquals("b", all.getValueAt(4, "s"))
        // NaN
        val nan = columnStoreOf("v" to dataColumnOf(Double::class, listOf(Double.NaN, 1.0, Double.NaN, null)))
        assertEquals(listOf<Any?>(Double.NaN, 1.0, 1.0, null), values(nan.fillNaNs("v").forward(), "v"))
        assertEquals(listOf<Any?>(Double.NaN, 1.0, 1.0, 1.0), values(nan.fillNA("v").forward(), "v"))
        // a condition of the row: the cells it chooses filled from those it does not
        val where = df.update("i").where { row, _ -> row["g"] == "y" }.forward()
        assertEquals(listOf<Any?>(1, 1, 4, 4, null, null), values(where, "i"))
    }

    @Test
    fun statistics() {
        val df = frame()
        assertEquals(listOf<Any?>(1.0, 1.5, 1.5, 1.5, 2.0, 1.5), values(df.fillNulls("v").withMean(), "v"))
        assertEquals(listOf<Any?>(1, 2, 4, 2, 2, 2), values(df.fillNulls("i").withMean(), "i")) // 7 / 3 truncated, as Polars
        assertEquals(listOf<Any?>(1, 1, 4, 1, 1, 2), values(df.fillNulls("i").withMin(), "i"))
        assertEquals(listOf<Any?>(1, 4, 4, 4, 4, 2), values(df.fillNulls("i").withMax(), "i"))
        assertEquals(listOf<Any?>(1, 2, 4, 2, 2, 2), values(df.fillNulls("i").withMedian(), "i"))
        assertEquals(listOf<Any?>("a", "a", "b", "a", "a", "c"), values(df.fillNulls("s").withMin(), "s"))
        assertEquals(listOf<Any?>("a", "c", "b", "c", "c", "c"), values(df.fillNulls("s").withMax(), "s"))
        val negative = columnStoreOf("i" to dataColumnOf(Int::class, listOf(-1, null, -4)))
        assertEquals(listOf<Any?>(-1, -2, -4), values(negative.fillNulls("i").withMean(), "i"))
        // no number: left as it is
        val none = columnStoreOf("v" to dataColumnOf(Double::class, listOf(null, null)))
        assertEquals(listOf<Any?>(null, null), values(none.fillNulls("v").withMean(), "v"))
    }

    @Test
    fun zeroOfTheClassOfTheColumn() {
        val df = frame()
        val zero = df.fillNulls("v", "i").withZero()
        val v = values(zero, "v")
        assertEquals(listOf<Any?>(1.0, 0.0, 0.0, 0.0, 2.0, 0.0), v)
        assertTrue(v.all { it is Double })
        assertEquals(Double::class, zero.getColumnClass("v"))
        assertEquals(listOf<Any?>(1, 0, 4, 0, 0, 2), values(zero, "i"))
        assertEquals(0.0, zero.getValueAt(1, "v"))
        val longs = columnStoreOf("l" to dataColumnOf(Long::class, listOf(5L, null)))
        assertEquals(listOf<Any?>(5L, 0L), values(longs.fillNulls("l").withZero(), "l"))
    }

    @Test
    fun withinGroups() {
        val df = frame()
        // x: rows 0, 2, 4; y: rows 1, 3, 5
        assertEquals(listOf<Any?>(1, null, 4, null, 4, 2), values(df.over("g").fillForward("i"), "i"))
        assertEquals(listOf<Any?>(1, 2, 4, 2, null, 2), values(df.over("g").fillBackward("i"), "i"))
        assertEquals(listOf<Any?>(1.0, null, 1.0, null, 2.0, null), values(df.over("g").fillForward("v", into = "f"), "f"))
    }

    @Test
    fun interpolation() {
        val df = columnStoreOf("y" to dataColumnOf(Int::class, listOf(null, 1, null, null, 4, null)))
        val result = df.interpolate("y")
        assertEquals(listOf<Any?>(null, 1.0, 2.0, 3.0, 4.0, null), values(result, "y"))
        assertEquals(Double::class, result.getColumnClass("y"))
        val by = columnStoreOf(
            "x" to doubleColumnOf(0.0, 1.0, 3.0, 4.0, 10.0),
            "y" to dataColumnOf(Double::class, listOf(1.0, null, null, 5.0, null)),
        )
        assertEquals(listOf<Any?>(1.0, 2.0, 4.0, 5.0, null), values(by.interpolate("y", by = "x"), "y"))
        val unsorted = columnStoreOf(
            "x" to doubleColumnOf(3.0, 0.0, 1.0, 4.0),
            "y" to dataColumnOf(Double::class, listOf(null, 1.0, null, 5.0)),
        )
        assertEquals(listOf<Any?>(4.0, 1.0, 2.0, 5.0), values(unsorted.interpolate("y", into = "z", by = "x"), "z"))
        // by dates
        val dates = columnStoreOf(
            "d" to dataColumnOf(LocalDate::class, listOf(LocalDate(2024, 1, 1), LocalDate(2024, 1, 2), LocalDate(2024, 1, 4), LocalDate(2024, 1, 5))),
            "y" to dataColumnOf(Double::class, listOf(1.0, null, null, 5.0)),
        )
        assertEquals(listOf<Any?>(1.0, 2.0, 4.0, 5.0), values(dates.interpolate("y", by = "d"), "y"))
        // within groups
        val groups = columnStoreOf(
            "g" to dataColumnOf("a", "b", "a", "b", "a", "b"),
            "y" to dataColumnOf(Double::class, listOf(0.0, 10.0, null, null, 4.0, 20.0)),
        )
        assertEquals(listOf<Any?>(0.0, 10.0, 2.0, 15.0, 4.0, 20.0), values(groups.over("g").interpolate("y"), "y"))
        assertEquals(listOf<Any?>(0.0, 10.0, 2.0, 15.0, 4.0, 20.0), values(groups.groupBy("g").interpolate("y"), "y"))
        assertEquals(0, columnStoreOf("y" to DoubleColumn(DoubleArray(0))).interpolate("y").rowCount)
    }

    @Test
    fun viewsAndChanges() {
        val source = MutableColumnStoreDataFrame(frame())
        val forward = source.fillNulls("v").forward()
        val mean = source.fillNulls("v").withMean()
        val line = source.interpolate("v", into = "w")
        assertEquals(listOf<Any?>(1.0, 1.0, 1.0, 1.0, 2.0, 2.0), values(forward, "v"))
        assertEquals(listOf<Any?>(1.0, 1.25, 1.5, 1.75, 2.0, null), values(line, "w"))
        source.setValueAt(2, "v", 4.0)
        assertEquals(listOf<Any?>(1.0, 1.0, 4.0, 4.0, 2.0, 2.0), values(forward, "v"))
        assertEquals(listOf<Any?>(1.0, 7.0 / 3, 4.0, 7.0 / 3, 2.0, 7.0 / 3), values(mean, "v"))
        assertEquals(listOf<Any?>(1.0, 2.5, 4.0, 3.0, 2.0, null), values(line, "w"))
        // a sorted view as input
        val sorted = frame().sortByDescending("i")
        assertEquals(listOf<Any?>(4, 2, 1, 1, 1, 1), values(sorted.fillNulls("i").forward(), "i"))
        assertEquals(listOf<Any?>(1.0, 1.0, 1.0, 2.0, 2.0, 2.0), values(sorted.fillNulls("v").backward(), "v"))
    }
}
