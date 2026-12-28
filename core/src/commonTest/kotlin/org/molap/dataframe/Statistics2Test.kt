/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.math.ln
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** skew, kurtosis, cov, mode, entropy, Spearman's correlation, quantile methods, product, and the new group aggregations, against Polars 2.2. */
class Statistics2Test {
    private fun frame() = columnStoreOf(
        "x" to dataColumnOf(Double::class, listOf(2.0, 8.0, null, 0.0, 4.0, 1.0, 8.0, 3.0)),
        "y" to dataColumnOf(Double::class, listOf(1.0, 9.0, 4.0, null, 3.0, 2.0, 7.0, 5.0)),
        "g" to dataColumnOf("a", "a", "b", "b", "a", "b", "a", "b"),
    )

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    @Test
    fun moments() {
        val df = frame()
        assertEquals(0.44411199437089105, df.skew("x")!!, 1e-12)
        assertEquals(0.5756349353141033, df.skew("x", bias = false)!!, 1e-12)
        assertEquals(-1.278085451595457, df.kurtosis("x")!!, 1e-12)
        assertEquals(-1.2674050838290967, df.kurtosis("x", bias = false)!!, 1e-12)
        assertEquals(1.7325949161709033, df.kurtosis("x", fisher = false, bias = false)!!, 1e-12)
        val two = columnStoreOf("v" to doubleColumnOf(2.0, 4.0))
        assertEquals(0.0, two.skew("v")!!, 0.0)
        assertNull(two.skew("v", bias = false))
        assertTrue(columnStoreOf("v" to doubleColumnOf(1.0, 1.0, 1.0)).skew("v")!!.isNaN())
        assertNull(columnStoreOf("v" to DoubleColumn(DoubleArray(0))).skew("v"))
    }

    @Test
    fun covariances() {
        val df = frame()
        assertEquals(8.4, df.cov("x", "y"), 1e-12)
        assertEquals(7.0, df.cov("x", "y", ddof = 0), 1e-12)
        val matrix = df.cov("x", "y")
        assertEquals(8.4, matrix, 1e-12)
        val all = df.cov(*arrayOf("x", "y"))
        assertEquals(listOf<Any?>("x", "y"), values(all, "column"))
        assertEquals(10.238095238095237, values(all, "x")[0] as Double, 1e-12)
        assertEquals(8.4, values(all, "x")[1] as Double, 1e-12)
        assertEquals(7.952380952380952, values(all, "y")[1] as Double, 1e-12)
        assertTrue(columnStoreOf("a" to doubleColumnOf(1.0), "b" to doubleColumnOf(2.0)).cov("a", "b").isNaN())
    }

    @Test
    fun spearman() {
        val df = frame()
        val r = df.corr("x", "y", method = CorrelationMethod.SPEARMAN)
        assertEquals(0.8696565534786727, values(r, "y")[0] as Double, 1e-12)
        assertEquals(1.0, values(r, "x")[0] as Double, 1e-12)
        // Pearson's by the method gives corr's
        assertEquals(values(df.corr("x", "y"), "y"), values(df.corr("x", "y", method = CorrelationMethod.PEARSON), "y"))
        // with nulls: the pairs of rows where both have a number
        val pairs = columnStoreOf(
            "a" to dataColumnOf(Double::class, listOf(1.0, 2.0, 3.0, 4.0, 5.0, null)),
            "b" to dataColumnOf(Double::class, listOf(5.0, 6.0, 7.0, 8.0, 7.0, 1.0)),
        )
        assertEquals(0.8207826816681233, values(pairs.corr("a", "b", method = CorrelationMethod.SPEARMAN), "b")[0] as Double, 1e-12)
    }

    @Test
    fun modeEntropyProduct() {
        val df = frame()
        assertEquals(listOf<Any?>(8.0), df.mode("x"))
        val withNulls = columnStoreOf("v" to dataColumnOf(Int::class, listOf(1, 2, 2, 3, 3, null, null, null)))
        assertEquals(listOf<Any?>(null), withNulls.mode("v"))
        assertEquals(listOf<Any?>(2, 3), withNulls.mode("v", dropNull = true))
        assertEquals(emptyList(), columnStoreOf("v" to DoubleColumn(DoubleArray(0))).mode("v"))
        assertEquals(1.58508217884913, df.entropy("x"), 1e-12)
        assertEquals(2.286790198827113, df.entropy("x", base = 2.0), 1e-12)
        assertEquals(-43.49837333848115, df.entropy("x", normalize = false), 1e-10)
        val p = columnStoreOf("v" to dataColumnOf(Int::class, listOf(1, 2, 3)))
        assertEquals(1.0114042647073518, p.entropy("v"), 1e-12)
        assertEquals(-(0.25 * ln(0.25) + 0.75 * ln(0.75)), columnStoreOf("v" to dataColumnOf(Double::class, listOf(1.0, null, 0.0, 3.0))).entropy("v"), 1e-12)
        assertEquals(0.0, df.product("x"), 0.0)
        assertEquals(6.0, columnStoreOf("v" to dataColumnOf(Int::class, listOf(2, null, 3))).product("v"), 0.0)
        assertEquals(1.0, columnStoreOf("v" to DoubleColumn(DoubleArray(0))).product("v"), 0.0)
        assertEquals(7, df.nUnique("x")) // 2, 8, null, 0, 4, 1, 3
        assertEquals(4, withNulls.nUnique("v"))
    }

    @Test
    fun quantileMethods() {
        val df = frame()
        val qs = listOf(0.0, 0.1, 0.3, 0.5, 0.75, 0.9, 1.0)
        val expected = mapOf(
            Interpolation.LINEAR to listOf(0.0, 0.6000000000000001, 1.7999999999999998, 3.0, 6.0, 8.0, 8.0),
            Interpolation.LOWER to listOf(0.0, 0.0, 1.0, 3.0, 4.0, 8.0, 8.0),
            Interpolation.HIGHER to listOf(0.0, 1.0, 2.0, 3.0, 8.0, 8.0, 8.0),
            Interpolation.NEAREST to listOf(0.0, 1.0, 2.0, 3.0, 8.0, 8.0, 8.0),
            Interpolation.MIDPOINT to listOf(0.0, 0.5, 1.5, 3.0, 6.0, 8.0, 8.0),
        )
        for ((method, values) in expected) {
            for ((k, q) in qs.withIndex()) {
                assertEquals(values[k], df.quantile("x", q, method)!!, 1e-12, "$method $q")
                assertEquals(values[k], df.percentile("x", q * 100, method)!!, 1e-12, "$method $q")
            }
        }
        // the former percentile, linear
        assertEquals(df.percentile("x", 30.0)!!, df.percentile("x", 30.0, Interpolation.LINEAR)!!, 1e-12)
        assertNull(columnStoreOf("v" to DoubleColumn(DoubleArray(0))).quantile("v", 0.5))
        // NaN the largest
        val nan = columnStoreOf("v" to doubleColumnOf(1.0, Double.NaN, 2.0))
        assertEquals(2.0, nan.quantile("v", 0.5)!!, 0.0)
        assertTrue(nan.quantile("v", 1.0)!!.isNaN())
        // against a sort, on random numbers with ties
        val random = Random(7)
        for (size in listOf(1, 2, 3, 10, 101, 1000)) {
            val numbers = DoubleArray(size) { random.nextInt(50).toDouble() }
            val sorted = numbers.sortedArray()
            val r = columnStoreOf("v" to DoubleColumn(numbers))
            for (q in listOf(0.0, 0.01, 0.25, 0.5, 0.7, 0.99, 1.0)) {
                for (method in Interpolation.entries) {
                    assertEquals(quantileOfSorted(sorted, 0, size, q, method), r.quantile("v", q, method)!!, 1e-9, "$size $q $method")
                }
            }
        }
    }

    @Test
    fun groupAggregations() {
        val df = frame()
        val g = df.groupBy("g").aggregate {
            skew("x", into = "s"); skew("x", into = "su", bias = false); kurtosis("x", into = "k"); kurtosis("x", into = "ku", bias = false)
            nUnique("x", into = "nu"); last("x", into = "l"); quantile("x", 0.3, into = "q", method = Interpolation.NEAREST)
            quantile("x", 0.3, into = "qm", method = Interpolation.MIDPOINT); product("x", into = "p")
        }
        fun check(column: String, expected: List<Double?>) {
            val actual = values(g, column)
            for (i in expected.indices) {
                val e = expected[i]
                if (e == null) assertNull(actual[i], "$column $i") else assertEquals(e, (actual[i] as Number).toDouble(), 1e-12, "$column $i")
            }
        }
        check("s", listOf(-0.21383343303319471, 0.38180177416060623))
        check("su", listOf(-0.37037037037037035, 0.9352195295828243))
        check("k", listOf(-1.7201646090534979, -1.4999999999999996))
        check("ku", listOf(-3.901234567901234, null))
        assertEquals(listOf<Any?>(3, 4), values(g, "nu"))
        check("l", listOf(8.0, 3.0))
        check("q", listOf(4.0, 1.0))
        check("qm", listOf(3.0, 0.5))
        check("p", listOf(512.0, 0.0))
        val ints = columnStoreOf("g" to dataColumnOf("a", "a", "b"), "v" to dataColumnOf(Int::class, listOf(3, 4, null)))
        assertEquals(listOf<Any?>(12L, 1L), values(ints.groupBy("g").aggregate { product("v") }, "v"))
        // on a filtered view, then after a change of the source
        val source = MutableColumnStoreDataFrame(frame())
        val last = source.filter { it.double("x") > 1.0 }.groupBy("g").aggregate { last("x"); nUnique("y") }
        assertEquals(listOf<Any?>(8.0, 3.0), values(last, "x"))
        assertEquals(listOf<Any?>(4, 1), values(last, "y"))
        source.setValueAt(7, "x", 0.5)
        assertEquals(listOf<Any?>(8.0), values(last, "x"))
    }
}
