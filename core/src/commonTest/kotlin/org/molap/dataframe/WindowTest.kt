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

/** shift, diff and rolling, of a data frame and within groups: the values expected are those of pandas 3.1. */
class WindowTest {
    private val n: Double? = null

    private fun frame() = columnStoreOf(
        "name" to dataColumnOf("a", "b", "c", "d", "e", "f", "g", "h"),
        "v" to dataColumnOf(Double::class, listOf(3.0, 1.0, null, 4.0, 1.0, 5.0, 9.0, 2.0)),
    )

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    private fun assertClose(expected: List<Double?>, actual: List<Any?>) {
        assertEquals(expected.size, actual.size, "sizes of $actual")
        for (i in expected.indices) {
            val e = expected[i]
            val a = actual[i]
            if (e == null) assertNull(a, "row $i of $actual") else assertEquals(e, a as Double, 1e-9, "row $i of $actual")
        }
    }

    @Test
    fun shiftsAnyColumn() {
        val df = frame()
        assertClose(listOf(n, n, 3.0, 1.0, n, 4.0, 1.0, 5.0), values(df.shift("v", 2), "v"))
        assertClose(listOf(1.0, n, 4.0, 1.0, 5.0, 9.0, 2.0, n), values(df.shift("v", -1), "v"))
        val names = df.shift("name", into = "previous")
        assertEquals(listOf(null, "a", "b", "c", "d", "e", "f", "g"), values(names, "previous"))
        assertEquals(String::class, names.getColumnClass("previous"))
        assertEquals(values(df, "name"), values(names, "name"))
        assertEquals(List(8) { null }, values(df.shift("v", 8), "v"))
    }

    @Test
    fun differences() {
        val df = frame()
        assertClose(listOf(n, -2.0, n, n, -3.0, 4.0, 4.0, -7.0), values(df.diff("v"), "v"))
        assertClose(listOf(n, -3.0, n, -1.0, -8.0, 3.0, n, n), values(df.diff("v", -2), "v"))
        val ints = columnStoreOf("i" to dataColumnOf(Int::class, listOf(1, 2, 4, 7, 11)))
        assertClose(listOf(n, n, 3.0, 5.0, 7.0), values(ints.diff("i", 2, into = "d"), "d"))
    }

    @Test
    fun rollingStatistics() {
        val df = frame()
        assertClose(listOf(n, n, n, n, n, 10.0, 15.0, 16.0), values(df.rolling(3).sum("v"), "v"))
        assertClose(listOf(3.0, 4.0, 4.0, 5.0, 5.0, 10.0, 15.0, 16.0), values(df.rolling(3, minPeriods = 1).sum("v"), "v"))
        assertClose(listOf(n, 2.0, 2.0, 2.5, 2.5, 10.0 / 3, 5.0, 16.0 / 3), values(df.rolling(3, minPeriods = 2).mean("v"), "v"))
        assertClose(listOf(3.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 2.0), values(df.rolling(3, minPeriods = 1).min("v"), "v"))
        assertClose(listOf(3.0, 3.0, 3.0, 4.0, 4.0, 5.0, 9.0, 9.0), values(df.rolling(3, minPeriods = 1).max("v"), "v"))
        assertClose(listOf(3.0, 2.0, 2.0, 2.5, 2.5, 4.0, 5.0, 5.0), values(df.rolling(3, minPeriods = 1).median("v"), "v"))
        assertClose(listOf(3.0, 1.5, 1.5, 1.75, 1.75, 2.5, 3.0, 3.5), values(df.rolling(3, minPeriods = 1).quantile("v", 0.25), "v"))
        assertClose(
            listOf(n, 1.4142135623730951, 1.4142135623730951, 2.1213203435596424, 2.1213203435596424, 2.0816659994661326, 4.0, 3.511884584284246),
            values(df.rolling(3, minPeriods = 2).std("v"), "v"),
        )
        assertClose(
            listOf(0.0, 1.0, 1.0, 2.25, 2.25, 2.888888888888889, 10.666666666666666, 8.222222222222221),
            values(df.rolling(3, minPeriods = 1).variance("v", ddof = 0), "v"),
        )
        assertClose(listOf(n, n, 2.0, 2.0, 2.0, 3.0, 3.0, 3.0), values(df.rolling(3).count("v"), "v"))
        assertClose(listOf(3.0, 3.0, 4.0, 4.0, 5.0, 9.0, 9.0, 9.0), values(df.rolling(3, minPeriods = 1, center = true).max("v"), "v"))
        val ranges = df.rolling(3, minPeriods = 1).apply("v", into = "range") { it.max() - it.min() }
        assertClose(listOf(0.0, 2.0, 2.0, 3.0, 3.0, 4.0, 8.0, 7.0), values(ranges, "range"))
        assertEquals(listOf("name", "v", "range"), ranges.columns().toList())
    }

    @Test
    fun centredWindowsOfEvenSize() {
        val df = columnStoreOf("v" to doubleColumnOf(1.0, 2.0, 3.0, 4.0, 5.0))
        assertClose(listOf(n, n, 10.0, 14.0, n), values(df.rolling(4, center = true).sum("v"), "v"))
        assertClose(listOf(n, 6.0, 9.0, 12.0, n), values(df.rolling(3, center = true).sum("v"), "v"))
    }

    @Test
    fun windowsMatchTheirDirectComputation() {
        val random = kotlin.random.Random(3)
        val numbers = List(500) { if (random.nextInt(10) == 0) null else random.nextInt(-50, 50).toDouble() }
        val df = columnStoreOf("v" to dataColumnOf(Double::class, numbers))
        for (window in listOf(1, 2, 5, 17)) for (center in listOf(false, true)) {
            val rolling = df.rolling(window, minPeriods = 1, center = center)
            val expected = numbers.indices.map { i ->
                val last = i + if (center) (window - 1) / 2 else 0
                numbers.subList(maxOf(0, last - window + 1), minOf(numbers.size, last + 1)).filterNotNull()
            }
            fun check(actual: DataFrame<*, String, *>, statistic: (List<Double>) -> Double) =
                assertClose(expected.map { if (it.isEmpty()) null else statistic(it) }, values(actual, "v"))
            check(rolling.sum("v")) { it.sum() }
            check(rolling.min("v")) { it.min() }
            check(rolling.max("v")) { it.max() }
            check(rolling.median("v")) { val s = it.sorted(); if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }
            val variance = values(rolling.variance("v", ddof = 0), "v")
            for (i in numbers.indices) {
                val w = expected[i]
                if (w.isEmpty()) continue
                val mean = w.average()
                assertEquals(w.sumOf { (it - mean) * (it - mean) } / w.size, variance[i] as Double, 1e-6, "window $window, row $i")
            }
        }
    }

    @Test
    fun withinGroups() {
        val df = columnStoreOf("k" to dataColumnOf("x", "y", "x", "x", "y", "x"), "v" to dataColumnOf(Int::class, listOf(1, 2, 3, null, 4, 5)))
        assertEquals(listOf(null, null, 1, 3, 2, null), values(df.groupBy("k").shift("v"), "v"))
        assertClose(listOf(n, n, 2.0, n, 2.0, n), values(df.groupBy("k").diff("v", into = "d"), "d"))
        assertClose(listOf(1.0, 2.0, 4.0, 3.0, 6.0, 5.0), values(df.groupBy("k").rolling(2, minPeriods = 1).sum("v", into = "s"), "s"))
    }

    @Test
    fun followsTheChangesOfItsSource() {
        val editable = MutableColumnStoreDataFrame(columnStoreOf("v" to doubleColumnOf(1.0, 2.0, 3.0)))
        val sums = editable.rolling(2).sum("v", into = "s")
        assertClose(listOf(n, 3.0, 5.0), values(sums, "s"))
        editable.setValueAt(1, "v", 10.0)
        assertClose(listOf(n, 11.0, 13.0), values(sums, "s"))
    }

    @Test
    fun rejectsWrongWindows() {
        val df = frame()
        assertFailsWith<IllegalArgumentException> { df.rolling(0) }
        assertFailsWith<IllegalArgumentException> { df.rolling(3, minPeriods = 4) }
        assertFailsWith<IllegalArgumentException> { df.rolling(3).sum("missing") }
        assertFailsWith<IllegalArgumentException> { df.shift("missing") }
        assertTrue(df.rolling(3).quantile("v", 0.0).rowCount == 8)
    }
}
