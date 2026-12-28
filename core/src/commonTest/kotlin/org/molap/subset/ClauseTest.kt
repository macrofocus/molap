/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.DataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.filter
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The clauses of the dimensions say the rows their filters keep: the expression of each,
 * evaluated by `DataFrame.filter`, keeps the same rows as the dimension, and that of the subset (the clauses joined by
 * AND) the rows of the subset; over random ranges of doubles (nulls, NaN, infinities), integers, longs and strings
 * (nulls), inverted or not, categories (nulls, values absent from the data, left out), bins of a histogram (values
 * below and above its range).
 */
class ClauseTest {
    private val rows = 800

    private fun frame(seed: Int): DataFrame<Int, String, Any?> {
        val random = Random(seed)
        return columnStoreOf(
            "d" to dataColumnOf(Double::class, List(rows) {
                when {
                    it % 23 == 0 -> null
                    it % 37 == 0 -> Double.NaN
                    it % 101 == 0 -> Double.POSITIVE_INFINITY
                    it % 103 == 0 -> Double.NEGATIVE_INFINITY
                    else -> random.nextDouble(-10.0, 10.0)
                }
            }),
            "i" to dataColumnOf(Int::class, List(rows) { if (it % 19 == 0) null else random.nextInt(-5, 40) }),
            "l" to dataColumnOf(Long::class, List(rows) { random.nextLong(-3_000_000_000L, 3_000_000_000L) }),
            "s" to dataColumnOf(String::class, List(rows) { if (it % 17 == 0) null else "s" + random.nextInt(30).toString().padStart(2, '0') + if (it % 5 == 0) "'q" else "" }),
            "cat" to dataColumnOf(String::class, List(rows) { if (it % 13 == 0) null else "c" + random.nextInt(6) }),
            "n" to dataColumnOf(Int::class, List(rows) { random.nextInt(4) }),
            // Below and above the range of the histogram, away from the bounds of its bins
            "e" to dataColumnOf(Double::class, List(rows) { if (it % 29 == 0) Double.POSITIVE_INFINITY else (random.nextInt(-100, 1100) + 0.37) / 1000.0 }),
        )
    }

    private fun keys(frame: DataFrame<Int, String, Any?>, addresses: IntArray?): Set<Int> =
        addresses?.map { frame.getRowKey(it) }?.toSet() ?: (0 until frame.rowCount).map { frame.getRowKey(it) }.toSet()

    private fun filtered(frame: DataFrame<Int, String, Any?>, expression: String): Set<Int> {
        val view = frame.filter(expression)
        return (0 until view.rowCount).map { view.getRowKey(it) }.toSet()
    }

    private fun check(label: String, frame: DataFrame<Int, String, Any?>, dimension: Dimension<Int>) {
        val clause = dimension.clause
        if (!dimension.hasFilter) {
            assertNull(clause, "$label: no clause without a filter")
            return
        }
        val expression = clause!!.expression
        if (expression == null) return
        assertEquals(keys(frame, dimension.activeIndices), filtered(frame, expression), "$label: $clause, $expression")
    }

    @Test
    fun expressionsKeepTheRowsOfTheFilters() {
        for (seed in 1..8) {
            val frame = frame(seed)
            val subset = SubsetDataFrame(frame)
            val d = subset.getOrdinalDimension("d")
            val i = subset.getOrdinalDimension("i")
            val l = subset.getOrdinalDimension("l")
            val s = subset.getOrdinalDimension("s")
            val cat = subset.getCategoricalDimension("cat")
            val n = subset.getCategoricalDimension("n")
            val e = subset.getDistributionDimension("e", FixedDistributionStrategy<Any?>(10, 0.0, 1.0))
            val random = Random(seed * 7 + 3)
            for (step in 0 until 40) {
                when (random.nextInt(8)) {
                    0 -> d.filterRange(random.nextDouble(-12.0, 12.0), random.nextDouble(-12.0, 12.0))
                    1 -> i.filterRange(random.nextInt(-8, 44), random.nextInt(-8, 44))
                    2 -> l.filterRange(random.nextLong(-3_500_000_000L, 3_500_000_000L), random.nextLong(-3_500_000_000L, 3_500_000_000L))
                    3 -> s.filterRange("s" + random.nextInt(30).toString().padStart(2, '0'), "s" + random.nextInt(30).toString().padStart(2, '0'))
                    4 -> cat.filterExactIterable(List(random.nextInt(1, 4)) { listOf("c0", "c1", "c2", "c3", "c4", "c5", null, "absent")[random.nextInt(8)] }.distinct())
                    5 -> n.filterExactIterable(List(random.nextInt(1, 3)) { random.nextInt(4) }.distinct())
                    6 -> e.filterExactIterable(List(random.nextInt(1, 5)) { listOf(-1, -2, 0, 1, 2, 5, 8, 9)[random.nextInt(8)] }.distinct())
                    7 -> listOf(d, i, l, s, cat, n, e)[random.nextInt(7)].filterAll()
                }
                val label = "seed $seed, step $step"
                for (dimension in listOf(d, i, l, s, cat, n, e)) check(label, frame, dimension)
                val expression = subset.expression!!
                assertEquals(subset.rows().toSet(), filtered(frame, expression), "$label: the subset, $expression")
            }
        }
    }

    /** Bins of values: a category each, by the order of the [categories], two of them in one bin. */
    private class Categories(private val categories: List<List<Any>>) : DistributionDimension.DistributionStrategy<Any?, Int> {
        override fun getBinStartValue(value: Int) = value.toDouble()
        override fun getBinEndValue(value: Int) = value + 1.0
        override val minValue get() = 0.0
        override val maxValue get() = categories.size.toDouble()
        override fun isBinnable(value: Any?) = value != null
        override fun valueToBin(value: Any?) = categories.indexOfFirst { value in it }
        override fun getBinValues(bin: Int): List<Any> = categories.getOrElse(bin) { emptyList() }
    }

    /** The bins chosen that are of values say these, not where the bins are, also when they are left out. */
    @Test
    fun binsOfValues() {
        val frame = frame(3)
        val subset = SubsetDataFrame(frame)
        val cat = subset.getDistributionDimension("cat", Categories(listOf(listOf("c3"), listOf("c0", "c5"), listOf("c1"), listOf("c2", "c4"))))
        val n = subset.getDistributionDimension("n", Categories(listOf(listOf(2), listOf(0), listOf(3, 1))))
        cat.filterExact(1)
        assertEquals("cat is c0 or c5" to "[cat] IN ('c0', 'c5')", cat.clause!!.run { text to expression })
        val random = Random(5)
        for (step in 0 until 60) {
            val dimension = if (step % 2 == 0) cat else n
            dimension.inverseFilter = random.nextInt(3) == 0
            if (random.nextInt(6) == 0) dimension.filterAll() else dimension.filterExactIterable(List(random.nextInt(1, 4)) { random.nextInt(if (dimension === cat) 4 else 3) }.distinct())
            for (d in listOf(cat, n)) if (d.hasFilter) {
                assertTrue(d.clause is Clause.Values, "step $step: ${d.clause}")
                assertTrue(d.clause!!.expression != null, "step $step: ${d.clause}")
            }
            check("step $step: cat", frame, cat)
            check("step $step: n", frame, n)
            assertEquals(subset.rows().toSet(), filtered(frame, subset.expression!!), "step $step: ${subset.expression}")
        }
    }

    /** A single value left out with those missing: `!=` kept the missing texts. */
    @Test
    fun valuesLeftOut() {
        val frame = frame(2)
        val subset = SubsetDataFrame(frame)
        for (column in listOf("cat", "n", "i", "s")) {
            val dimension = subset.getCategoricalDimension(column)
            val value = frame.getValueAt(1, column)
            for (values in listOf(listOf(null), listOf(value), listOf(value, null), listOf(value, null, frame.getValueAt(2, column)).distinct())) {
                dimension.inverseFilter = true
                dimension.filterExactIterable(values)
                check("$column: all but $values", frame, dimension)
            }
            dimension.filterAll()
            dimension.inverseFilter = false
        }
    }

    @Test
    fun inWords() {
        val frame = frame(1)
        val subset = SubsetDataFrame(frame)
        assertEquals(emptyList(), subset.clauses)
        assertEquals("TRUE", subset.expression)
        subset.getOrdinalDimension("d").filterRange(-2.5, 7.0)
        subset.getOrdinalDimension("s").filterRange("s20", "s05")
        subset.getCategoricalDimension("cat").filterExact("c1", null)
        subset.getDistributionDimension("e", FixedDistributionStrategy<Any?>(10, 0.0, 1.0)).filterExact(8, 9, -2, 2)
        assertEquals(
            listOf(
                "d between -2.5 and 7",
                "s not between s05 and s20",
                "cat is c1 or missing",
                "e from 0.2 to 0.30000000000000004 (excluded) or at least 0.8",
            ),
            subset.clauses.map { it.text },
        )
        assertEquals(
            listOf(
                "[d] BETWEEN -2.5 AND 7.0",
                "[s] NOT BETWEEN 's05' AND 's20' AND [s] IS NOT NULL",
                "([cat] IS NULL OR [cat] = 'c1')",
                "([e] >= 0.2 AND [e] < 0.30000000000000004) OR ([e] >= 0.8 AND [e] <= 1.7976931348623157E308)",
            ),
            subset.clauses.map { it.expression },
        )
        assertTrue(subset.expression!!.startsWith("([d] BETWEEN -2.5 AND 7.0) AND ("))
    }

    /** The two zeros, which `=` takes as the same, also where -0.0 is written as 0 (JavaScript). */
    @Test
    fun bothZeros() {
        val frame: DataFrame<Int, String, Any?> = columnStoreOf("m" to dataColumnOf(Any::class, listOf<Any?>(0.0, -0.0, "a", null, 1.0)))
        val subset = SubsetDataFrame(frame)
        val zeros = subset.getDistributionDimension("m", Categories(listOf(listOf(0.0, -0.0), listOf("a"), listOf(1.0))))
        zeros.filterExact(0)
        assertEquals(setOf(0, 1), filtered(frame, zeros.clause!!.expression!!))
        assertEquals("m is 0", zeros.clause!!.text)
        assertEquals("[m] = -0.0", Clause.Values("m", listOf(-0.0)).expression)
        assertEquals(setOf(0, 1), filtered(frame, Clause.Values("m", listOf(-0.0)).expression!!))
        assertEquals(setOf(0, 1), filtered(frame, Clause.Values("m", listOf(0.0)).expression!!))
    }

    @Test
    fun valuesWithoutALiteral() {
        val clause = Clause.Interval("day", kotlinx.datetime.LocalDate(2026, 1, 1), kotlinx.datetime.LocalDate(2026, 3, 31))
        assertEquals("day between 2026-01-01 and 2026-03-31", clause.text)
        assertNull(clause.expression)
        assertEquals("12 rows chosen", Clause.Rows(12).text)
        assertNull(Clause.Rows(12).expression)
    }
}
