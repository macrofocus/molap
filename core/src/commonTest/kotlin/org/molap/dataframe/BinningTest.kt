/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** cut, qcut, clip, toDummies and hconcat: labels and values as Polars 2.2 gives them. */
class BinningTest {
    private fun frame() = columnStoreOf("v" to dataColumnOf(Double::class, listOf(0.5, 1.0, 1.5, 2.0, 3.0, null, Double.NaN, -1.0)))

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    @Test
    fun cuts() {
        val df = frame()
        val cut = df.cut("v", doubleArrayOf(1.0, 2.0), into = "bin")
        assertEquals(listOf<Any?>("(-inf, 1]", "(-inf, 1]", "(1, 2]", "(1, 2]", "(2, inf]", null, null, "(-inf, 1]"), values(cut, "bin"))
        val column = cut.columnSlice("bin")!!.column
        assertIs<DictionaryColumn<*>>(column)
        assertEquals(listOf<Any?>("(-inf, 1]", "(1, 2]", "(2, inf]"), column.dictionary)
        assertEquals(
            listOf<Any?>("[-inf, 1)", "[1, 2)", "[1, 2)", "[2, inf)", "[2, inf)", null, null, "[-inf, 1)"),
            values(df.cut("v", doubleArrayOf(1.0, 2.0), leftClosed = true), "v"),
        )
        assertEquals(
            listOf<Any?>("(0.25, 1.5]", "(0.25, 1.5]", "(0.25, 1.5]", "(1.5, inf]", "(1.5, inf]", null, null, "(-inf, 0.25]"),
            values(df.cut("v", doubleArrayOf(0.25, 1.5)), "v"),
        )
        assertEquals(listOf<Any?>("a", "a", "b", "b", "c", null, null, "a"), values(df.cut("v", doubleArrayOf(1.0, 2.0), listOf("a", "b", "c")), "v"))
        val small = columnStoreOf("v" to doubleColumnOf(1.0, 2.5, 1e-5, 123.456))
        assertEquals(listOf<Any?>("(0.00001, 2.5]", "(0.00001, 2.5]", "(-inf, 0.00001]", "(2.5, inf]"), values(small.cut("v", doubleArrayOf(1e-5, 2.5)), "v"))
        assertFailsWith<IllegalArgumentException> { df.cut("v", doubleArrayOf(2.0, 1.0)) }
        assertFailsWith<IllegalArgumentException> { df.cut("v", doubleArrayOf(1.0), listOf("a")) }
        // integers
        val ints = columnStoreOf("i" to intColumnOf(1, 5, 10))
        assertEquals(listOf<Any?>("(-inf, 5]", "(-inf, 5]", "(5, inf]"), values(ints.cut("i", doubleArrayOf(5.0)), "i"))
    }

    @Test
    fun quantileCuts() {
        val df = frame()
        assertEquals(listOf<Any?>("lo", "lo", "hi", "hi", "hi", null, null, "lo"), values(df.qcut("v", doubleArrayOf(0.5), listOf("lo", "hi")), "v"))
        assertEquals(
            listOf<Any?>("(-inf, 1.25]", "(-inf, 1.25]", "(1.25, inf]", "(1.25, inf]", "(1.25, inf]", null, null, "(-inf, 1.25]"),
            values(df.qcut("v", 2), "v"),
        )
        val ties = columnStoreOf("v" to doubleColumnOf(1.0, 1.0, 1.0, 1.0, 2.0))
        assertFailsWith<IllegalArgumentException> { ties.qcut("v", doubleArrayOf(0.25, 0.5)).readValues("v") }
        assertEquals(listOf<Any?>("(-inf, 1]", "(-inf, 1]", "(-inf, 1]", "(-inf, 1]", "(1, inf]"), values(ties.qcut("v", doubleArrayOf(0.25, 0.5), allowDuplicates = true), "v"))
        // the quantiles follow the values
        val source = MutableColumnStoreDataFrame(columnStoreOf("v" to doubleColumnOf(1.0, 2.0, 3.0, 4.0)))
        val halves = source.qcut("v", 2, into = "h")
        assertEquals(listOf<Any?>("(-inf, 2.5]", "(-inf, 2.5]", "(2.5, inf]", "(2.5, inf]"), values(halves, "h"))
        source.setValueAt(3, "v", 10.0)
        assertEquals("(-inf, 2.5]", values(halves, "h")[1])
        source.setValueAt(0, "v", 5.0)
        assertEquals(listOf<Any?>("(4, inf]", "(-inf, 4]", "(-inf, 4]", "(4, inf]"), values(halves, "h"))
    }

    @Test
    fun clips() {
        val df = frame()
        val clipped = values(df.clip("v", 0.0, 2.0), "v")
        assertEquals(listOf<Any?>(0.5, 1.0, 1.5, 2.0, 2.0, null), clipped.take(6))
        assertTrue((clipped[6] as Double).isNaN())
        assertEquals(0.0, clipped[7])
        assertEquals(listOf<Any?>(0.5, 1.0, 1.5, 1.5, 1.5), values(df.clip("v", upper = 1.5, into = "c"), "c").take(5))
        assertEquals(-1.0, values(df.clip("v", lower = -5.0), "v")[7])
        val ints = columnStoreOf("i" to dataColumnOf(Int::class, listOf(1, 5, 10, null)))
        val c = ints.clip("i", 2.5, 7.5)
        assertEquals(Int::class, c.getColumnClass("i"))
        assertEquals(listOf<Any?>(2, 5, 7, null), values(c, "i"))
        assertFailsWith<IllegalArgumentException> { df.clip("v", 2.0, 1.0) }
        // the geometric clip is still there beside it (another overload)
        assertEquals(listOf<Any?>(1.0, 1.0, 1.5), values(frame().sortBy("v").clip("v", 1.0, 1.5), "v").drop(1).take(3))
    }

    @Test
    fun dummies() {
        val df = columnStoreOf("a" to dataColumnOf("b", "a", null, "c", "a"), "z" to intColumnOf(1, 2, 3, 4, 5))
        val dummies = df.toDummies("a")
        assertEquals(listOf("a_a", "a_b", "a_c", "a_null", "z"), dummies.columns().toList())
        assertEquals(listOf<Any?>(0, 1, 0, 0, 1), values(dummies, "a_a"))
        assertEquals(listOf<Any?>(1, 0, 0, 0, 0), values(dummies, "a_b"))
        assertEquals(listOf<Any?>(0, 0, 1, 0, 0), values(dummies, "a_null"))
        assertEquals(Int::class, dummies.getColumnClass("a_c"))
        assertEquals(listOf("a_b", "a_c", "a_null", "z"), df.toDummies("a", dropFirst = true).columns().toList())
        // numbers ordered by value (as pandas), named by a function
        val numbers = columnStoreOf("n" to intColumnOf(10, 2, 1))
        assertEquals(listOf("n=1", "n=2", "n=10"), numbers.toDummies("n") { "n=$it" }.columns().toList())
        // a change of the values changes the columns
        val source = MutableColumnStoreDataFrame(columnStoreOf("a" to dataColumnOf("x", "y")))
        val view = source.toDummies("a")
        assertEquals(listOf("a_x", "a_y"), view.columns().toList())
        source.setValueAt(1, "a", "w")
        assertEquals(listOf("a_w", "a_x"), view.columns().toList())
        assertEquals(listOf<Any?>(0, 1), values(view, "a_w"))
    }

    @Test
    fun horizontalConcat() {
        val left = columnStoreOf("a" to intColumnOf(1, 2, 3), "b" to dataColumnOf("x", "y", "z"))
        val right = columnStoreOf("c" to doubleColumnOf(0.5, 1.5, 2.5))
        val both = left.hconcat(right)
        assertEquals(listOf("a", "b", "c"), both.columns().toList())
        assertEquals(listOf<Any?>(0.5, 1.5, 2.5), values(both, "c"))
        assertEquals(1.5, both.getValueAt(1, "c"))
        assertEquals(Double::class, both.getColumnClass("c"))
        // a sorted view beside: row by row
        val sorted = left.sortByDescending("a")
        val side = sorted.hconcat(right)
        assertEquals(listOf<Any?>(3, 2, 1), values(side, "a"))
        assertEquals(listOf<Any?>(0.5, 1.5, 2.5), values(side, "c"))
        assertEquals(0.5, side.getValueAt(2, "c")) // the row of key 2 is the first
        assertFailsWith<IllegalArgumentException> { left.hconcat(left) }
        assertFailsWith<IllegalArgumentException> { left.hconcat(columnStoreOf("d" to intColumnOf(1))) }
        // changes of either followed
        val source = MutableColumnStoreDataFrame(right)
        val view = left.hconcat(source)
        source.setValueAt(0, "c", 9.0)
        assertEquals(listOf<Any?>(9.0, 1.5, 2.5), values(view, "c"))
    }

    /** Bins of the same label are one value for whatever tells them apart: groups, counts, distinct values, joins. */
    @Test
    fun aLabelOfSeveralBins() {
        val df = columnStoreOf("v" to dataColumnOf(Int::class, listOf(1, 5, 9, null, 2)))
        val labels = listOf("edge", "middle", "edge")
        for (binned in listOf(df.cut("v", doubleArrayOf(3.0, 7.0), labels, into = "bin"), df.qcut("v", doubleArrayOf(0.5, 0.9), labels, into = "bin"))) {
            val bins = binned.readValues("bin").toList()
            assertEquals(setOf("edge", "middle", null), bins.toSet())
            val groups = binned.groupBy("bin").aggregate { count("n") }
            assertEquals(bins.groupingBy { it }.eachCount(), groups.readValues("bin").toList().zip(groups.readValues("n").map { it as Int }).toMap())
            assertEquals(3, groups.rowCount)
            assertEquals(listOf(2), binned.filter { it["bin"] != null }.groupBy().aggregate { countDistinct("bin", into = "n") }.readValues("n").map { (it as Number).toInt() })
        }
        assertEquals(listOf<Any?>("edge", "middle", "edge", null, "edge"), df.cut("v", doubleArrayOf(3.0, 7.0), labels).readValues("v").toList())
    }
}
