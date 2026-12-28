/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.AbstractDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.columnSlice
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.filterDouble
import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.random.Random
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The rows a range filter keeps ([DefaultOrdinalDimension]): the same from the arrays of a column store (doubles with
 * nulls and NaN, ints, longs), from the values of a slice (strings), from a filtered view (a remapped slice) and cell
 * by cell from a data frame without slices, for ranges in order and inverted, against the rule written out here.
 */
class OrdinalDimensionTest {
    private val rows = 2_000
    private val random = Random(7)

    private val doubles: List<Double?> = List(rows) { if (it % 17 == 0) null else if (it % 31 == 0) Double.NaN else random.nextDouble(-10.0, 10.0) }
    private val ints: List<Int?> = List(rows) { if (it % 13 == 0) null else random.nextInt(-50, 50) }
    private val longs: List<Long?> = List(rows) { if (it % 11 == 0) null else random.nextLong(-1_000L, 1_000L) }
    private val strings: List<String?> = List(rows) { if (it % 19 == 0) null else "s${random.nextInt(100).toString().padStart(2, '0')}" }

    private val store: DataFrame<Int, String, Any?> = columnStoreOf(
        "d" to dataColumnOf(Double::class, doubles),
        "i" to dataColumnOf(Int::class, ints),
        "l" to dataColumnOf(Long::class, longs),
        "s" to dataColumnOf(String::class, strings),
    )

    /** The same columns, read cell by cell only. */
    private class ListDataFrame(private val columns: Map<String, List<Any?>>, private val classes: Map<String, KClass<*>>) :
        AbstractDataFrame<Int, String, Any?>() {
        override val rowIndex: UniqueIndex<Int> = IntegerRangeUniqueIndex(0, columns.values.first().size - 1)
        override val columnIndex: UniqueIndex<String> = DefaultUniqueIndex(*columns.keys.toTypedArray())
        override fun getRowClass(row: Int): KClass<*>? = Any::class
        override fun getColumnClass(column: String): KClass<out Any> = classes.getValue(column)
        override fun getValueAt(row: Int, column: String): Any? = columns.getValue(column)[row]
    }

    private val cells: DataFrame<Int, String, Any?> = ListDataFrame(
        mapOf("d" to doubles, "i" to ints, "l" to longs, "s" to strings),
        mapOf("d" to Double::class, "i" to Int::class, "l" to Long::class, "s" to String::class),
    )

    /** The rule: in [from, to], or outside (to, from) when inverted; nulls and NaN never. */
    @Suppress("UNCHECKED_CAST")
    private fun expected(frame: DataFrame<Int, String, Any?>, column: String, from: Any, to: Any): List<Int> =
        (0 until frame.rowCount).filter { address ->
            when (val v = frame.getValueAt(frame.getRowKey(address), column)) {
                null -> false
                is Number -> {
                    val x = v.toDouble()
                    val f = (from as Number).toDouble()
                    val t = (to as Number).toDouble()
                    if (f <= t) x >= f && x <= t else x > f || x < t
                }
                else -> {
                    val c = v as Comparable<Any>
                    if ((from as Comparable<Any>) <= to) c >= from && c <= to else c > from || c < to
                }
            }
        }

    private fun check(frame: DataFrame<Int, String, Any?>, column: String, ranges: List<Pair<Any, Any>>) {
        val subset = SubsetDataFrame(frame)
        val dimension = subset.getOrdinalDimension(column)
        for ((from, to) in ranges) {
            dimension.filterRange(from, to)
            assertEquals(expected(frame, column, from, to), dimension.activeIndices!!.toList(), "$column in $from..$to")
            assertEquals(dimension.activeIndices!!.size, subset.rowCount)
        }
        dimension.filterAll()
        assertNull(dimension.activeIndices)
        assertEquals(frame.rowCount, subset.rowCount)
    }

    private val numberRanges = listOf<Pair<Any, Any>>(-5.0 to 5.0, 5.0 to -5.0, -100.0 to 100.0, 0.0 to 0.0, 3 to 7, 7 to 3, -20L to 20L, 2.5 to 2.5)

    @Test
    fun numbersFromTheArrays() {
        for (column in listOf("d", "i", "l")) {
            assertNotNull(store.columnSlice(column))
            check(store, column, numberRanges)
        }
    }

    @Test
    fun numbersCellByCell() {
        for (column in listOf("d", "i", "l")) {
            assertNull(cells.columnSlice(column))
            check(cells, column, numberRanges)
        }
    }

    @Test
    fun stringsFromASliceAndCellByCell() {
        val ranges = listOf<Pair<Any, Any>>("s10" to "s40", "s40" to "s10", "s00" to "s99", "s20" to "s20")
        check(store, "s", ranges)
        check(cells, "s", ranges)
    }

    /** A filtered view gives its columns as slices remapped to its rows: the addresses are those of the view. */
    @Test
    fun aFilteredView() {
        val view = store.filterDouble("i") { it > 0 }
        assertNotNull(view.columnSlice("d")?.addresses)
        check(view, "d", numberRanges)
        check(view, "s", listOf("s10" to "s40", "s40" to "s10"))
    }

    @Test
    fun numbersInRangeOfASlice() {
        val slice = store.columnSlice("d")!!
        assertEquals(expected(store, "d", -1.0, 1.0), numbersInRange(slice, -1.0, 1.0)!!.toList())
        assertEquals(expected(store, "d", 1.0, -1.0), numbersInRange(slice, 1.0, -1.0)!!.toList())
        assertNull(numbersInRange(store.columnSlice("s")!!, 0.0, 1.0))
    }
}
