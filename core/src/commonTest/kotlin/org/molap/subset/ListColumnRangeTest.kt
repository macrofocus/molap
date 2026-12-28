/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.filter
import kotlinx.datetime.LocalDate
import org.molap.dataframe.AbstractDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import kotlin.random.Random
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** The range of a column of lists, maps or arrays, which have no order of their own: they were in no range, nor outside of one. */
class ListColumnRangeTest {
    /** Gives a new array each time a cell is read, as a data frame over JSON does. */
    private class ReadAnew(val frame: DataFrame<Int, String, Any?>) : AbstractDataFrame<Int, String, Any?>() {
        override val rowIndex get() = frame.rowIndex
        override val columnIndex get() = frame.columnIndex
        override fun getRowClass(row: Int) = frame.getRowClass(row)
        override fun getColumnClass(column: String) = frame.getColumnClass(column)
        override fun getValueAt(row: Int, column: String): Any? = frame.getValueAt(row, column).let { if (it is Array<*>) it.copyOf() else it }
    }

    private class Column(type: KClass<*>, val values: List<Any?>) {
        private val frame: DataFrame<Int, String, Any?> = ReadAnew(columnStoreOf("v" to dataColumnOf(type, values)))
        private val subset = SubsetDataFrame(frame)
        val dimension = subset.getOrdinalDimension("v")

        /** The numbers of the rows kept. */
        val kept: List<Int> get() = subset.rows().toList()

        fun range(from: Any, to: Any): List<Int> = dimension.filterRange(from, to).let { kept }
        fun allBut(value: Any): List<Int> = dimension.filterOut(value).let { kept }
    }

    @Test
    fun byTheirTexts() {
        val lists = Column(List::class, listOf(listOf("b"), listOf("a", "c"), null, listOf("a"), listOf("c", "a"), emptyList<Any?>(), listOf("a", "c")))
        assertEquals(listOf(1, 3, 6), lists.range(listOf("a", "c"), listOf("a")))
        assertEquals(listOf(0, 4), lists.range(listOf("b"), listOf("c", "a")))
        // Outside: above the first or below the second
        assertEquals(listOf(1, 4, 5, 6), lists.range(listOf("b"), listOf("a")))
        assertEquals(listOf(0, 3, 4, 5), lists.allBut(listOf("a", "c")))
        assertEquals(listOf(1, 6), lists.range(listOf("a", "c"), listOf("a", "c")))
        lists.dimension.filterAll()
        assertEquals(List(7) { it }, lists.kept)

        val arrays = Column(Array::class, listOf(arrayOf<Any?>("b"), arrayOf<Any?>("a", 1), null, arrayOf<Any?>("a", 1), emptyArray<Any?>()))
        assertEquals(listOf(1, 3), arrays.range(arrayOf<Any?>("a", 1), arrayOf<Any?>("a", 1)))
        assertEquals(listOf(0, 1, 3), arrays.range(arrayOf<Any?>("a"), arrayOf<Any?>("c")))
        val maps = Column(Map::class, listOf(mapOf("k" to 1), mapOf("k" to arrayOf("a", "b")), mapOf("j" to 1)))
        assertEquals(listOf(0, 2), maps.range(mapOf("a" to 0), mapOf("k" to 1)))
        assertEquals(listOf(1), maps.range(mapOf("k" to arrayOf("a", "a")), mapOf("l" to 0)))
    }

    /** After the numbers, the dates and the texts of a column of no one type. */
    @Test
    fun afterTheTexts() {
        val day = LocalDate(2026, 1, 2)
        val mixed = Column(Any::class, listOf(listOf("a"), "z", 5, intArrayOf(1, 2), Double.NaN, null, day, "[a]"))
        assertEquals(listOf(0, 1, 3, 7), mixed.range("[a]", listOf("b")))
        assertEquals(listOf(1, 2, 6, 7), mixed.range(0, "z"))
        assertEquals(listOf(0, 3), mixed.range(intArrayOf(1, 2), listOf("a")))
        assertEquals(listOf(1, 2, 3, 6, 7), mixed.allBut(listOf("a")))
        assertEquals(listOf(0, 1, 2, 3, 6), mixed.allBut("[a]"))
    }

    /** The clause says the range by the texts; the language of the expressions has no list. */
    @Test
    fun theClause() {
        val arrays = Column(Any::class, listOf(intArrayOf(1, 2), intArrayOf(3)))
        arrays.range(intArrayOf(1, 2), intArrayOf(3))
        assertEquals("v between 1, 2 and 3", arrays.dimension.clause!!.text)
        assertNull(arrays.dimension.clause!!.expression)
        arrays.allBut(intArrayOf(3))
        assertEquals("v is not 3", assertIs<Clause.Interval>(arrays.dimension.clause).text)
        assertNull(arrays.dimension.clause!!.expression)
    }

    /** Neither bytes, nor an object of another class, nor more elements than a list of things has: a vector, a time series. */
    @Test
    fun withoutAPlace() {
        class Other
        val inside = mapOf("a" to List(14) { it }, "b" to List(14) { it })
        val nested = mapOf("a" to List(15) { it }, "b" to List(14) { it })
        val without = listOf(byteArrayOf(1), Other(), DoubleArray(31), List(31) { 0 }, nested, listOf(List(30) { 0 }), Double.NaN, null)
        for (value in without) assertNull(RangeOrder.placeOf(value))
        val values = listOf<Any?>("a", listOf("a"), IntArray(30), inside)
        for (value in values) assertEquals(0, RangeOrder.compare(RangeOrder.placeOf(value)!!, RangeOrder.placeOf(value)!!))
        for (value in listOf("a", 1, 2.5, true, LocalDate(2026, 1, 2))) assertEquals(value, RangeOrder.placeOf(value))
        val mixed = Column(Any::class, without + values)
        assertEquals(List(3) { without.size + 1 + it }, mixed.range("b", mapOf("\uFFFF" to 0)))
        assertEquals(List(3) { without.size + 1 + it }, mixed.allBut("a"))
    }

    /** The expression of a range among the texts and numbers that leaves lists in keeps the same rows. */
    @Test
    fun theExpressionKeepsTheLists() {
        val values = listOf("a", "b", listOf("x"), 5, intArrayOf(1, 2), mapOf("k" to 1), null)
        val frame = columnStoreOf("v" to dataColumnOf(Any::class, values))
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val dimension = subset.getOrdinalDimension("v")
        fun check(vararg rows: Int) {
            assertEquals(rows.toList(), subset.rows().toList())
            assertEquals(rows.toList(), frame.filter(subset.expression!!).rows().toList())
        }
        dimension.filterOut("a"); check(1, 2, 3, 4, 5)
        dimension.filterRange("b", "a"); check(2, 3, 4, 5)
        dimension.filterRange(5, 3); check(0, 1, 2, 4, 5)
        dimension.filterRange(5, "a"); check(0, 3)
    }

    /** Any ranges, compared with the order of the places. */
    @Test
    fun anyRanges() {
        val random = Random(3)
        fun value(depth: Int = 0): Any? = when (random.nextInt(if (depth < 2) 9 else 5)) {
            0 -> null
            1 -> random.nextInt(3)
            2 -> random.nextInt(3) / 2.0
            3, 4 -> listOf("", "a", "b", "[a]", ", ")[random.nextInt(5)]
            5 -> List(random.nextInt(3)) { value(depth + 1) }
            6 -> Array(random.nextInt(3)) { value(depth + 1) }
            7 -> IntArray(random.nextInt(3)) { random.nextInt(3) }
            else -> List(random.nextInt(3)) { "k$it" to value(depth + 1) }.toMap()
        }
        repeat(300) {
            val onlyLists = random.nextBoolean()
            val values = List(random.nextInt(1, 30)) { value().takeIf { !onlyLists || it is List<*> } }
            val column = Column(if (onlyLists) List::class else Any::class, values)
            val places = values.map { RangeOrder.placeOf(it) }
            repeat(10) {
                val from = value().takeIf { !onlyLists || it is List<*> } ?: listOf("a")
                val to = value().takeIf { !onlyLists || it is List<*> } ?: listOf("b")
                val (a, b) = RangeOrder.placeOf(from)!! to RangeOrder.placeOf(to)!!
                val inside = RangeOrder.compare(a, b) <= 0
                fun isIn(place: Any) = if (inside) RangeOrder.compare(place, a) >= 0 && RangeOrder.compare(place, b) <= 0
                    else RangeOrder.compare(place, a) > 0 || RangeOrder.compare(place, b) < 0
                assertEquals(places.indices.filter { row -> places[row]?.let { isIn(it) } == true }, column.range(from, to), "$a to $b of $places")
                assertEquals(places.indices.filter { row -> places[row]?.let { RangeOrder.compare(it, a) != 0 } == true }, column.allBut(from), "all but $a of $places")
            }
        }
    }
}
