/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.AppendableDataFrame
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.filter.FilterEvent
import org.molap.filter.FilterListener
import org.molap.filter.SimpleIndexFilter
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The rows that each source keeps by a question ([RowsDimension]): with the other filters, asked again when the data change,
 * changed in one step, and the rows that every filter but one keeps ([SubsetDataFrame.activeIndicesWithout]).
 */
class RowsDimensionTest {
    private fun numbers(count: Int): ColumnStoreDataFrame<Int, String> = columnStoreOf(
        "x" to DoubleColumn(DoubleArray(count) { it.toDouble() }),
        "g" to dataColumnOf(String::class, List(count) { "g" + it % 3 }),
    )

    private fun below(limit: Double): (DataFrame<Int, String, Any?>) -> IntArray = { frame ->
        (0 until frame.rowCount).filter { (frame.getValueAt(frame.getRowKey(it), "x") as Double) < limit }.toIntArray()
    }

    private fun even(frame: DataFrame<Int, String, Any?>): IntArray =
        (0 until frame.rowCount).filter { (frame.getValueAt(frame.getRowKey(it), "x") as Double).toInt() % 2 == 0 }.toIntArray()

    private fun hiddenCounts(filter: SimpleIndexFilter<Int>): List<Int> = ArrayList<Int>().also { told ->
        filter.addFilterListener(object : FilterListener<Int> {
            override fun filterChanged(event: FilterEvent<Int>) {
                told += filter.filteredCount
            }
        })
    }

    @Test
    fun sourcesDoNotUndoEachOther() {
        val subset = SubsetDataFrame<Int, String, Any?>(numbers(10))
        val brush = subset.getRowsDimension("brush")
        val lasso = subset.getRowsDimension("lasso")
        assertSame(brush, subset.getRowsDimension("brush"))
        assertNotSame<Any>(brush, lasso)
        assertNull(subset.rowsDimensionOrNull("other"))
        brush.keepRows(question = below(6.0))
        lasso.keepRows("even", ::even)
        assertEquals(listOf(0, 2, 4), subset.rows().toList())
        assertEquals(listOf(0, 2, 4, 6, 8), subset.activeIndicesWithout(brush)?.toList())
        assertEquals(listOf(0, 1, 2, 3, 4, 5), subset.activeIndicesWithout(lasso)?.toList())
        val clauses = subset.clauses
        assertEquals(listOf("6 rows chosen", "even"), clauses.map { it.text })
        assertIs<Clause.Rows>(clauses[1])
        assertNull(subset.expression)
        brush.clear()
        assertEquals(listOf(0, 2, 4, 6, 8), subset.rows().toList())
        assertNull(subset.activeIndicesWithout(lasso))
        subset.reset()
        assertEquals(10, subset.rowCount)
        assertTrue(subset.clauses.isEmpty())
    }

    @Test
    fun changesInOneStep() {
        val filter = SimpleIndexFilter<Int>()
        val subset = SubsetDataFrame<Int, String, Any?>(numbers(10), filter)
        val told = hiddenCounts(filter)
        val brush = subset.getRowsDimension("brush")
        brush.keepRows(question = below(5.0))
        brush.keepRows(question = below(4.0))
        // The same rows: nobody is told
        brush.keepRows(question = below(3.5))
        brush.clear()
        brush.clear()
        assertEquals(listOf(5, 6, 0), told)
    }

    @Test
    fun askedAgainWhenTheDataChange() {
        val live = AppendableDataFrame(listOf("x" to Double::class))
        live.append(List(10) { listOf(it.toDouble()) })
        val subset = SubsetDataFrame<Int, String, Any?>(live)
        val brush = subset.getRowsDimension("brush")
        brush.keepRows(question = below(5.0))
        fun kept() = subset.rows().map { live.getValueAt(it, "x") }
        live.append(listOf(listOf(100.0), listOf(1.5)))
        assertEquals(listOf<Any?>(0.0, 1.0, 2.0, 3.0, 4.0, 1.5), kept())
        live.removeFirst(3)
        assertEquals(listOf<Any?>(3.0, 4.0, 1.5), kept())
        brush.keepRows(question = below(4.0))
        assertEquals(listOf<Any?>(3.0, 1.5), kept())
    }

    @Test
    fun askedAgainWhenAValueChanges() {
        val table = MutableColumnStoreDataFrame(numbers(6))
        val subset = SubsetDataFrame<Int, String, Any?>(table)
        subset.getRowsDimension("brush").keepRows(question = below(3.0))
        table.setValueAt(1, "x", 50.0)
        table.setValueAt(5, "x", 0.5)
        assertEquals(listOf(0, 2, 5), subset.rows().toList())
    }

    @Test
    fun removedAndAddedAgain() {
        val subset = SubsetDataFrame<Int, String, Any?>(numbers(6))
        val brush = subset.getRowsDimension("brush")
        brush.keepRows(question = below(2.0))
        subset.removeDimension(brush)
        assertEquals(6, subset.rowCount)
        assertNull(subset.rowsDimensionOrNull("brush"))
        subset.addDimension(brush)
        assertEquals(2, subset.rowCount)
        assertSame(brush, subset.getRowsDimension("brush"))
    }

    @Test
    fun anyOrderOfTheRowsAndNoneBeyondTheEnd() {
        val subset = SubsetDataFrame<Int, String, Any?>(numbers(6))
        subset.getRowsDimension("click").keepRows { intArrayOf(4, 1, 99, 4, -1) }
        assertEquals(listOf(1, 4), subset.rows().toList())
        subset.getRowsDimension("click").keepRows { intArrayOf(1, 5, 6) }
        assertEquals(listOf(1, 5), subset.rows().toList())
    }

    @Test
    fun aQuestionThatFailsLeavesTheOneBefore() {
        val subset = SubsetDataFrame<Int, String, Any?>(numbers(6))
        val brush = subset.getRowsDimension("brush")
        brush.keepRows(question = below(2.0))
        assertFailsWith<IllegalStateException> { brush.keepRows { error("no such column") } }
        assertEquals(listOf(0, 1), subset.rows().toList())
        subset.getOrdinalDimension("x").filterRange(1.0, 5.0)
        assertEquals(listOf(1), subset.rows().toList())
    }

    @Test
    fun aQuestionThatFailsOnceTheDataChangedCanBeReplaced() {
        for (isCleared in listOf(false, true)) {
            val table = MutableColumnStoreDataFrame(numbers(6))
            val subset = SubsetDataFrame<Int, String, Any?>(table)
            val brush = subset.getRowsDimension("brush")
            brush.keepRows { frame ->
                check((0 until frame.rowCount).none { frame.getValueAt(frame.getRowKey(it), "x") == 50.0 }) { "no such value" }
                below(3.0)(frame)
            }
            assertFailsWith<IllegalStateException> { table.setValueAt(1, "x", 50.0) }
            if (isCleared) brush.clear() else brush.keepRows(question = below(2.0))
            assertEquals(if (isCleared) (0..5).toList() else listOf(0), subset.rows().toList())
        }
    }

    @Test
    fun withTheOtherDimensionsAtRandom() {
        val random = Random(7)
        val count = 300
        val x = DoubleArray(count) { random.nextDouble() * 10 }
        val g = List(count) { "g" + random.nextInt(4) }
        val frame = columnStoreOf("x" to DoubleColumn(x), "g" to dataColumnOf(String::class, g))
        val filter = SimpleIndexFilter<Int>()
        val subset = SubsetDataFrame<Int, String, Any?>(frame, filter)
        val category = subset.getCategoricalDimension("g")
        val range = subset.getOrdinalDimension("x")
        val brushes = listOf("a", "b").map { subset.getRowsDimension(it) }
        val keeps = Array<(Int) -> Boolean>(4) { { true } }
        val hidden = HashSet<Int>()
        filter.addFilterListener(object : FilterListener<Int> {
            override fun filterChanged(event: FilterEvent<Int>) {
                hidden.addAll(event.filtered)
                hidden.removeAll(event.unfiltered.toSet())
            }
        })
        repeat(400) { step ->
            when (val which = random.nextInt(4)) {
                0 -> if (random.nextInt(4) == 0) { category.filterAll(); keeps[0] = { true } } else {
                    val level = "g" + random.nextInt(4)
                    category.filterExact(level)
                    keeps[0] = { g[it] == level }
                }
                1 -> if (random.nextInt(4) == 0) { range.filterAll(); keeps[1] = { true } } else {
                    val from = random.nextDouble() * 5
                    range.filterRange(from, from + 4)
                    keeps[1] = { x[it] >= from && x[it] <= from + 4 }
                }
                else -> if (random.nextInt(4) == 0) { brushes[which - 2].clear(); keeps[which] = { true } } else {
                    val modulo = random.nextInt(1, 5)
                    brushes[which - 2].keepRows { f -> (0 until f.rowCount).filter { it % modulo == 0 }.toIntArray() }
                    keeps[which] = { it % modulo == 0 }
                }
            }
            fun expected(without: Int) = (0 until count).filter { row -> keeps.indices.all { it == without || keeps[it](row) } }
            assertEquals(expected(-1), subset.rows().toList(), "step $step")
            assertEquals(count - expected(-1).size, hidden.size, "step $step")
            val dimensions = listOf(category, range, brushes[0], brushes[1])
            for ((k, dimension) in dimensions.withIndex()) {
                assertEquals(expected(k), subset.activeIndicesWithout(dimension)?.toList() ?: (0 until count).toList(), "step $step, without $k")
            }
            for (level in category.bins!!) assertEquals(expected(0).count { g[it] == level }.toDouble(), category.getActiveDensity(level), "step $step")
        }
    }
}
