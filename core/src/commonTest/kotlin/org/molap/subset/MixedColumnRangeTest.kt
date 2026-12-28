/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import org.molap.dataframe.AppendableDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.filter
import org.molap.filter.FilterEvent
import org.molap.filter.FilterListener
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The range of a column of numbers and texts, and of others of no one type: a number was in no range with a text for a limit,
 * nor a text in one of numbers, not even outside of it.
 */
class MixedColumnRangeTest {
    private fun frame(values: List<Any?>): DataFrame<Int, String, Any?> = columnStoreOf("m" to dataColumnOf(Any::class, values))

    private class Column(val values: List<Any?>, frame: DataFrame<Int, String, Any?>) {
        val subset = SubsetDataFrame(frame)
        val dimension = subset.getOrdinalDimension("m")
        val kept: List<Any?> get() = subset.rows().map { values[it] }.toList()

        fun range(from: Any, to: Any): List<Any?> {
            dimension.filterRange(from, to)
            return kept
        }

        fun allBut(value: Any): List<Any?> {
            dimension.filterOut(value)
            return kept
        }
    }

    private fun column(vararg values: Any?) = Column(values.toList(), frame(values.toList()))

    @Test
    fun numbersBeforeTexts() {
        val m = column("b", 10, null, "a", 0.5, Double.NaN, 9, "5x", 9.0, "12")
        assertEquals(listOf<Any?>(10, 9, 9.0), m.range(1, 10))
        assertEquals(listOf<Any?>(10, "a", 9, "5x", 9.0, "12"), m.range(9, "a"))
        assertEquals(listOf<Any?>("a", "5x", "12"), m.range("12", "a"))
        assertEquals(listOf<Any?>("b", "a", "5x"), m.range("5x", "zzz"))
        // Outside: above the first or below the second
        assertEquals(listOf<Any?>("b", "a", 0.5, "5x", "12"), m.range(10, 9))
        assertEquals(listOf<Any?>("b", 0.5), m.range("a", 9))
        assertEquals(listOf<Any?>("b", 10, 0.5, 9, 9.0), m.range("a", "12"))
        m.dimension.filterAll()
        assertEquals(10, m.subset.rowCount)
    }

    /** All the values but one: from a value to itself, it alone. */
    @Test
    fun allButOne() {
        val m = column("b", 10, null, "a", 9, Double.NaN, 9.0, "9")
        assertEquals(listOf<Any?>(9, 9.0), m.range(9, 9))
        assertEquals(listOf<Any?>("b", 10, "a", "9"), m.allBut(9))
        val clause = m.dimension.clause as Clause.Interval
        assertEquals("m is not 9", clause.text)
        assertEquals("m is not 9", clause.toString())
        assertTrue(clause.inverted)
        assertEquals<Any>(9, clause.from)
        assertEquals<Any>(9, clause.to)
        assertEquals(listOf<Any?>("b", 10, 9, 9.0, "9"), m.allBut("a"))
        assertEquals("[m] NOT BETWEEN 'a' AND 'a' AND [m] IS NOT NULL", m.dimension.clause!!.expression)
        assertEquals(listOf<Any?>("b", 10, null, "a", 9, Double.NaN, 9.0, "9"), m.allBut("a").let { m.dimension.filterAll(); m.kept })
        assertEquals("m between a and b", Clause.Interval("m", "a", "b").text)
        // Of a column of numbers too
        val numbers = columnStoreOf("x" to dataColumnOf(Double::class, listOf(1.0, 2.0, null, 3.0, 2.0)))
        val subset = SubsetDataFrame<Int, String, Any?>(numbers)
        subset.getOrdinalDimension("x").filterOut(2)
        assertEquals(listOf(0, 3), subset.rows().toList())
        subset.getOrdinalDimension("x").filterRange(2.0, 3.0)
        assertEquals(listOf(1, 3, 4), subset.rows().toList())
    }

    /** A range that goes to an end of the values: those that come to be beyond it are in it, and never left out in between. */
    @Test
    fun openAtAnEnd() {
        for (type in listOf(Any::class, Double::class)) {
            val frame = AppendableDataFrame(listOf("m" to type))
            val isMixed = type == Any::class
            val high: Any = if (isMixed) "b" else 7.0
            fun append(vararg values: Any?) = frame.append(values.map { listOf(it) })
            append(1.0, 2.0, 3.0, null, high)
            val subset = SubsetDataFrame<Int, String, Any?>(frame)
            val filtered = ArrayList<Int>()
            subset.getOutputFilter()!!.addFilterListener(object : FilterListener<Int> {
                override fun filterChanged(event: FilterEvent<Int>) { filtered.addAll(event.filtered) }
            })
            fun kept() = subset.rows().map { frame.getValueAt(it, "m") }.toList()
            val dimension = subset.getOrdinalDimension("m")
            dimension.filterRange(2.0, high, isOpenBelow = false, isOpenAbove = true)
            assertEquals(listOf(2.0, 3.0, high), kept())
            filtered.clear()
            val higher: Any = if (isMixed) "c" else Double.POSITIVE_INFINITY
            append(higher, 0.5, Double.NaN, 2.5)
            assertEquals(listOf(2.0, 3.0, high, higher, 2.5), kept())
            assertEquals(emptySet(), filtered.intersect(subset.rows().toSet()), "$type")
            assertEquals<Any?>(2.0 to high, dimension.from to dimension.to)
            dimension.filterRange(1.0, 2.5, isOpenBelow = true, isOpenAbove = false)
            assertEquals(listOf(1.0, 2.0, 0.5, 2.5), kept())
            filtered.clear()
            append(-1.0, 2.75)
            assertEquals(listOf(1.0, 2.0, 0.5, 2.5, -1.0), kept())
            assertEquals(emptySet(), filtered.intersect(subset.rows().toSet()), "$type")
            // Set as any other, it is closed again
            dimension.filterRange(1.0, 2.5)
            assertEquals(listOf(1.0, 2.0, 2.5), kept())
        }
    }

    @Test
    fun dates() {
        val day = LocalDate(2026, 3, 1)
        val later = LocalDate(2026, 5, 1)
        val time = LocalDateTime(2026, 4, 1, 12, 0)
        val m = column(day, "n/a", later, 7, time, true)
        assertEquals(listOf<Any?>(day, later), m.range(day, later))
        assertEquals(listOf<Any?>("n/a", 7, time, true), m.range(later, day))
        assertEquals(listOf<Any?>(day, later, time, true), m.range(true, time))
        assertNull(m.dimension.clause!!.expression)
    }

    /** A column of one type and limits of another: no row, inside nor outside, as `<` of expressions. */
    @Test
    fun columnsOfOneType() {
        val frame = columnStoreOf(
            "i" to dataColumnOf(Int::class, listOf(1, 2, null, 50)),
            "s" to dataColumnOf(String::class, listOf("1", "b", null, "50")),
            "size" to dataColumnOf(Size::class, listOf(Size.LARGE, Size.SMALL, null, Size.MEDIUM)),
        )
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        fun kept(column: String, from: Any, to: Any): List<Int> {
            val dimension = subset.getOrdinalDimension(column)
            dimension.filterRange(from, to)
            return subset.rows().toList().also { rows ->
                dimension.clause!!.expression?.let { assertEquals(rows, frame.filter(it).rows().toList(), "$column: $it") }
                dimension.filterAll()
            }
        }
        for ((from, to) in listOf("a" to "b", "b" to "a", 1 to "b", "b" to 1, true to false)) assertEquals(emptyList(), kept("i", from, to), "$from to $to")
        for ((from, to) in listOf(1 to 60, 60 to 1, 1 to "b", "b" to 1)) assertEquals(emptyList(), kept("s", from, to), "$from to $to")
        assertEquals(listOf(1, 3), kept("i", 2, 50.0))
        assertEquals(listOf(1), kept("s", "a", "z"))
        assertEquals(listOf(1, 3), kept("size", Size.SMALL, Size.MEDIUM))
        assertEquals(listOf(0), kept("size", Size.MEDIUM, Size.SMALL))
    }

    /** Amounts of two currencies do not compare. */
    private class Money(val currency: String, val amount: Int) : Comparable<Money> {
        override fun compareTo(other: Money): Int {
            require(currency == other.currency) { "Currency mismatch" }
            return amount.compareTo(other.amount)
        }

        override fun toString(): String = "$currency $amount"
    }

    /** A value that does not compare with the limits is in no range. */
    @Test
    fun valuesThatDoNotCompare() {
        val values = listOf(Money("EUR", 1), Money("EUR", 5), null, Money("EUR", 3), Money("USD", 3), Money("EUR", 7))
        for (type in listOf(Money::class, Any::class)) {
            val frame = columnStoreOf("m" to dataColumnOf(type, values))
            val subset = SubsetDataFrame<Int, String, Any?>(frame)
            subset.getOrdinalDimension("m").filterRange(values[0]!!, values[1]!!)
            assertEquals(listOf(0, 1, 3), subset.rows().toList(), "$type")
        }
    }

    private enum class Size {
        SMALL,
        MEDIUM { override fun toString(): String = "in between" },
        LARGE
    }

    /**
     * Random ranges: the rows are those between the places of the limits in the order, and those that the expression of the
     * clause keeps, where there is one.
     */
    @Test
    fun randomRanges() {
        for (seed in 1..6) {
            val random = Random(seed)
            val values = List(300) {
                when (random.nextInt(8)) {
                    0 -> null
                    1 -> if (random.nextBoolean()) Double.NaN else random.nextBoolean()
                    2, 3 -> random.nextInt(-4, 12)
                    4 -> if (random.nextInt(3) == 0) listOf<Any>(Int.MIN_VALUE, Int.MAX_VALUE, 9007199254740992L, 9007199254740993L, -9007199254740993L, Long.MIN_VALUE, Long.MAX_VALUE)[random.nextInt(7)] else random.nextInt(-8, 24) / 2.0
                    5 -> random.nextInt(-4, 12).toString()
                    else -> listOf("a", "b", "5x", "<1", "it's", "", "B", "two\nlines\r", "\\n")[random.nextInt(9)]
                }
            }
            val order = values.filter { it != null && !(it is Double && it.isNaN()) }.map { it!! }.distinct().sortedWith(RangeOrder)
            val frame = frame(values)
            val m = Column(values, frame)
            repeat(60) {
                val from = order.random(random)
                val to = order.random(random)
                val allBut = random.nextInt(8) == 0
                val expected = when {
                    allBut -> order.filter { RangeOrder.compare(it, to) != 0 }
                    RangeOrder.compare(from, to) <= 0 -> order.filter { RangeOrder.compare(it, from) >= 0 && RangeOrder.compare(it, to) <= 0 }
                    else -> order.filter { RangeOrder.compare(it, from) > 0 || RangeOrder.compare(it, to) < 0 }
                }
                val label = "seed $seed: " + if (allBut) "all but $to" else "$from to $to"
                if (allBut) m.dimension.filterOut(to) else m.dimension.filterRange(from, to)
                val rows = values.indices.filter { values[it] in expected }
                if (!allBut && RangeOrder.compare(from, to) <= 0) {
                    val (below, above) = random.nextBoolean() to random.nextBoolean()
                    m.dimension.filterRange(from, to, below, above)
                    val open = order.filter { (below || RangeOrder.compare(it, from) >= 0) && (above || RangeOrder.compare(it, to) <= 0) }
                    assertEquals(values.indices.filter { values[it] in open }, m.subset.rows().toList(), "$label, open below: $below, above: $above")
                    m.dimension.filterRange(from, to)
                }
                assertEquals(rows, m.subset.rows().toList(), label)
                val expression = m.dimension.clause!!.expression!!
                val view = frame.filter(expression)
                assertEquals(rows, view.rows().toList(), "$label: $expression")
            }
        }
    }
}
