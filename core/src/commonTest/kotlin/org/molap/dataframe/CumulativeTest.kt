/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The cumulative family, pctChange, rank methods and window aggregates (over): the values expected are those of Polars 2.2. */
class CumulativeTest {
    private val n: Double? = null
    private val NaN = Double.NaN

    private fun frame() = columnStoreOf(
        "g" to dataColumnOf("a", "b", "a", "b", "a", "a", "b", "a"),
        "v" to dataColumnOf(Double::class, listOf(3.0, 1.0, null, 4.0, 1.0, Double.NaN, 2.0, 5.0)),
        "i" to dataColumnOf(Int::class, listOf(3, 1, null, 4, 1, 5, 2, 1)),
    )

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    private fun assertClose(expected: List<Any?>, actual: List<Any?>) {
        assertEquals(expected.size, actual.size, "sizes of $actual")
        for (i in expected.indices) {
            val e = expected[i]
            val a = actual[i]
            when {
                e == null -> assertNull(a, "row $i of $actual")
                e is Double && e.isNaN() -> assertTrue((a as Double).isNaN(), "row $i of $actual")
                e is Double -> assertEquals(e, (a as Number).toDouble(), 1e-12, "row $i of $actual")
                else -> assertEquals(e, a, "row $i of $actual")
            }
        }
    }

    @Test
    fun cumulativeFamily() {
        val df = frame()
        assertClose(listOf(3.0, 3.0, n, 4.0, 4.0, 4.0, 4.0, 5.0), values(df.cumMax("v"), "v"))
        assertClose(listOf(3.0, 1.0, n, 1.0, 1.0, 1.0, 1.0, 1.0), values(df.cumMin("v"), "v"))
        assertClose(listOf(3.0, 3.0, n, 12.0, 12.0, NaN, NaN, NaN), values(df.cumProd("v"), "v"))
        assertEquals(listOf<Any?>(1, 2, 2, 3, 4, 5, 6, 7), values(df.cumCount("v", into = "c"), "c"))
        assertClose(listOf(5.0, 5.0, n, 5.0, 5.0, 5.0, 5.0, 5.0), values(df.cumMax("v", reverse = true), "v"))
        // integers stay integers
        val max = df.cumMax("i")
        assertEquals(Int::class, max.getColumnClass("i"))
        assertEquals(listOf<Any?>(3, 3, null, 4, 4, 5, 5, 5), values(max, "i"))
        val product = df.cumProd("i", into = "p")
        assertEquals(Long::class, product.getColumnClass("p"))
        assertEquals(listOf<Any?>(3L, 3L, null, 12L, 12L, 60L, 120L, 120L), values(product, "p"))
        assertEquals(listOf("g", "v", "i", "p"), product.columns().toList())
        // an empty data frame
        val empty = columnStoreOf("v" to DoubleColumn(DoubleArray(0)))
        assertEquals(0, empty.cumMax("v").rowCount)
        assertEquals(emptyList(), values(empty.cumCount("v"), "v"))
    }

    @Test
    fun cumulativeWithinGroups() {
        val df = frame()
        assertClose(listOf(3.0, 1.0, n, 4.0, 3.0, 3.0, 4.0, 5.0), values(df.groupBy("g").cumMax("v"), "v"))
        assertClose(listOf(3.0, 1.0, n, 4.0, 3.0, 3.0, 4.0, 5.0), values(df.over("g").cumMax("v"), "v"))
        assertEquals(listOf<Any?>(1, 1, 1, 2, 2, 3, 3, 4), values(df.over("g").cumCount("v"), "v"))
        assertClose(listOf(3.0, 1.0, n, 5.0, 4.0, NaN, 7.0, NaN), values(df.over("g").cumSum("v"), "v"))
        assertClose(listOf(3.0, 1.0, n, 1.0, 1.0, 1.0, 1.0, 1.0), values(df.groupBy("g").cumMin("v"), "v"))
        assertEquals(listOf<Any?>(3L, 1L, null, 4L, 3L, 15L, 8L, 15L), values(df.groupBy("g").cumProd("i"), "i"))
    }

    @Test
    fun percentChanges() {
        val df = frame()
        assertClose(listOf(n, -0.6666666666666666, n, n, -0.75, 4.0, -0.6, -0.5), values(df.pctChange("i", into = "p"), "p"))
        assertClose(listOf(n, n, n, 3.0, n, 0.25, 1.0, -0.8), values(df.pctChange("i", 2), "i"))
        assertClose(listOf(n, n, n, 3.0, n, 4.0, -0.5, -0.8), values(df.over("g").pctChange("i"), "i"))
        assertClose(listOf(n, n, n, 3.0, n, 4.0, -0.5, -0.8), values(df.groupBy("g").pctChange("i"), "i"))
        assertEquals(Double::class, df.pctChange("i").getColumnClass("i"))
    }

    @Test
    fun rankMethods() {
        val df = columnStoreOf("r" to dataColumnOf(Double::class, listOf(3.0, 1.0, null, 4.0, 1.0, Double.NaN, 2.0, 1.0)))
        fun ranks(method: RankMethod, descending: Boolean = false) = values(df.rank("r", "k", method, descending), "k")
        assertClose(listOf(5.0, 2.0, n, 6.0, 2.0, 7.0, 4.0, 2.0), ranks(RankMethod.AVERAGE))
        assertClose(listOf(3.0, 6.0, n, 2.0, 6.0, 1.0, 4.0, 6.0), ranks(RankMethod.AVERAGE, true))
        assertEquals(listOf<Any?>(5, 1, null, 6, 1, 7, 4, 1), ranks(RankMethod.MIN))
        assertEquals(listOf<Any?>(3, 5, null, 2, 5, 1, 4, 5), ranks(RankMethod.MIN, true))
        assertEquals(listOf<Any?>(5, 3, null, 6, 3, 7, 4, 3), ranks(RankMethod.MAX))
        assertEquals(listOf<Any?>(3, 7, null, 2, 7, 1, 4, 7), ranks(RankMethod.MAX, true))
        assertEquals(listOf<Any?>(3, 1, null, 4, 1, 5, 2, 1), ranks(RankMethod.DENSE))
        assertEquals(listOf<Any?>(3, 5, null, 2, 5, 1, 4, 5), ranks(RankMethod.DENSE, true))
        assertEquals(listOf<Any?>(5, 1, null, 6, 2, 7, 4, 3), ranks(RankMethod.ORDINAL))
        assertEquals(listOf<Any?>(3, 5, null, 2, 6, 1, 4, 7), ranks(RankMethod.ORDINAL, true))
        assertEquals(Double::class, df.rank("r", "k", RankMethod.AVERAGE).getColumnClass("k"))
        assertEquals(Int::class, df.rank("r", "k", RankMethod.DENSE).getColumnClass("k"))
        // the former rank, average, still there (without NaN: on JS it ranks NaN as equal to a number)
        val plain = columnStoreOf("r" to dataColumnOf(Double::class, listOf(3.0, 1.0, null, 4.0, 1.0, 2.0)))
        assertEquals(values(plain.rank("r", "k"), "k"), values(plain.rank("r", "k", RankMethod.AVERAGE), "k"))
        // strings
        val names = columnStoreOf("s" to dataColumnOf("b", "a", null, "b", "c"))
        assertEquals(listOf<Any?>(2, 1, null, 2, 3), values(names.rank("s", "k", RankMethod.DENSE), "k"))
        // within groups
        val f = frame()
        assertClose(listOf(2.0, 1.0, n, 3.0, 1.0, 4.0, 2.0, 3.0), values(f.over("g").rank("v"), "v"))
        assertEquals(listOf<Any?>(2, 3, null, 1, 3, 1, 2, 3), values(f.groupBy("g").rank("i", method = RankMethod.DENSE, descending = true), "i"))
    }

    @Test
    fun windowAggregates() {
        val df = frame()
        val over = df.over("g")
        assertClose(listOf(NaN, 2.3333333333333335, NaN, 2.3333333333333335, NaN, NaN, 2.3333333333333335, NaN), values(over.mean("v", into = "m"), "m"))
        assertEquals(listOf<Any?>(10L, 7L, 10L, 7L, 10L, 10L, 7L, 10L), values(over.sum("i"), "i"))
        assertEquals(listOf<Any?>(5, 3, 5, 3, 5, 5, 3, 5), values(over.count("n"), "n"))
        assertClose(listOf(3.0, 1.0, 3.0, 1.0, 3.0, 3.0, 1.0, 3.0), values(over.first("v"), "v"))
        assertClose(listOf(5.0, 2.0, 5.0, 2.0, 5.0, 5.0, 2.0, 5.0), values(over.last("v"), "v"))
        assertEquals(listOf<Any?>(4, 3, 4, 3, 4, 4, 3, 4), values(over.nUnique("i"), "i"))
        assertEquals(listOf<Any?>(1, 1, 1, 1, 1, 1, 1, 1), values(over.min("i"), "i"))
        assertClose(listOf(4.0, 2.0, 4.0, 2.0, 4.0, 4.0, 2.0, 4.0), values(over.median("v"), "v"))
        val a = 1.9148542155126762
        val b = 1.5275252316519468
        assertClose(listOf(a, b, a, b, a, a, b, a), values(over.std("i"), "i"))
        assertClose(List(8) { 1.0 }, values(over.quantile("i", 0.25, method = Interpolation.LOWER), "i"))
        // several at once: one in place of its column, the others at the end
        val both = over.aggregate { mean("i"); count("n"); max("v", into = "top") }
        assertEquals(listOf("g", "v", "i", "n", "top"), both.columns().toList())
        assertEquals(Double::class, both.getColumnClass("i"))
        assertClose(listOf(2.5, 2.3333333333333335, 2.5), values(both, "i").take(3))
        // without keys: one group
        assertEquals(List<Any?>(8) { 17L }, values(df.over().sum("i", into = "total"), "total"))
    }

    @Test
    fun viewsAndChanges() {
        // a sorted view as input
        val sorted = frame().sortBy("v")
        assertClose(listOf(1.0, 1.0, 2.0, 3.0, 4.0, 5.0, 5.0, n), values(sorted.cumMax("v"), "v"))
        assertEquals(listOf<Any?>(1, 1, 2, 3, 3, 1, 4, null), values(sorted.over("g").rank("i", method = RankMethod.MIN), "i"))
        // a change of the source followed
        val source = MutableColumnStoreDataFrame(frame())
        val max = source.cumMax("v", into = "m")
        val mean = source.over("g").mean("i", into = "mi")
        assertClose(listOf(3.0, 3.0, n, 4.0, 4.0, 4.0, 4.0, 5.0), values(max, "m"))
        assertClose(listOf(2.5, 2.3333333333333335), values(mean, "mi").take(2))
        source.setValueAt(1, "v", 10.0)
        source.setValueAt(1, "i", 4)
        assertClose(listOf(3.0, 10.0, n, 10.0, 10.0, 10.0, 10.0, 10.0), values(max, "m"))
        assertClose(listOf(2.5, 3.3333333333333335), values(mean, "mi").take(2))
    }
}
