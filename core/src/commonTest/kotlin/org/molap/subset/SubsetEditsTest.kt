/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.AppendableDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import org.molap.dataframe.DelegatedDataFrame
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.add
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.remove
import org.molap.dataframe.select
import org.molap.filter.FilterEvent
import org.molap.filter.FilterListener
import org.molap.filter.SimpleIndexFilter
import org.molap.search.TextIndex
import org.molap.selection.SimpleSelection
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/** A timer that fires at once: the subset then reduces its dimensions from their active indices. */
internal class ImmediateTimer : UpdateTimer {
    private val listeners = ArrayList<UpdateTimerListener>()
    override fun restart() = listeners.toList().forEach { it.timerTriggered() }
    override fun addTimerListener(listener: UpdateTimerListener) { listeners.add(listener) }
    override fun removeTimerListener(listener: UpdateTimerListener) { listeners.remove(listener) }
}

/**
 * The counts of the bins, the active bins and the groups after the values, the rows or the bins changed while other
 * dimensions filter: those of a subset made anew over the same data with the same filters.
 */
class SubsetEditsTest {
    /** The sum of the numbers of a column per bin: the values of the rows matter, not only their bins. */
    private class SumReducer(private val frame: DataFrame<Int, String, Any?>, private val column: String) : Reducer<Int, Any?> {
        override fun getNumber(row: Int): Number? = frame.getValueAt(row, column) as Number?
        override fun add(sums: MutableMap<Any?, Double>, bin: Any?, row: Int): Double =
            ((sums[bin] ?: 0.0) + (getNumber(row)?.toDouble() ?: 0.0)).also { sums[bin] = it }
        override fun remove(sums: MutableMap<Any?, Double>, bin: Any?, row: Int): Double =
            ((sums[bin] ?: 0.0) - (getNumber(row)?.toDouble() ?: 0.0)).also { sums[bin] = it }
    }

    private fun small() = MutableColumnStoreDataFrame(
        columnStoreOf(
            "x" to dataColumnOf(Double::class, listOf(0.1, 0.2, 0.8, 0.9)),
            "c" to dataColumnOf(String::class, listOf("a", "b", "a", "b")),
        )
    )

    private fun counts(dimension: BinningDimension<Int, Any?>): Map<Any?, Pair<Double, Double>> =
        dimension.bins!!.associateWith { dimension.getActiveDensity(it) to dimension.getDensity(it) }

    @Suppress("UNCHECKED_CAST")
    private fun SubsetDataFrame<Int, String, Any?>.categories(column: String) = getCategoricalDimension(column) as BinningDimension<Int, Any?>

    @Test
    fun aCategoryEditedWhileARangeFilters() {
        val frame = small()
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val c = subset.categories("c")
        subset.getOrdinalDimension("x").filterRange(0.0, 0.5)
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (1.0 to 2.0), "b" to (1.0 to 2.0)), counts(c))

        frame.setValueAt(3, "c", "a")
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (1.0 to 3.0), "b" to (1.0 to 1.0)), counts(c))
        assertEquals(setOf<Any?>("a", "b"), c.activeBins!!.toSet())
        assertEquals(1.0, c.maxActiveDensity)
        assertEquals(2.0, c.sumActiveDensity)
    }

    /** The row edited is kept by the range: the count was right only by the bin it left. */
    @Test
    fun aNewCategoryWhileARangeFilters() {
        val frame = small()
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val c = subset.categories("c")
        val range = subset.getOrdinalDimension("x")
        range.filterRange(0.0, 0.5)
        frame.setValueAt(2, "c", "z")
        // Read by the change of the range alone
        range.filterRange(0.5, 1.0)
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (0.0 to 1.0), "b" to (1.0 to 2.0), "z" to (1.0 to 1.0)), counts(c))
        assertEquals(setOf<Any?>("b", "z"), c.activeBins!!.toSet())
        range.filterAll()
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (1.0 to 1.0), "b" to (2.0 to 2.0), "z" to (1.0 to 1.0)), counts(c))
    }

    /** The value filtered on is edited: the counts of the other dimension follow, although no filter changed. */
    @Test
    fun aValueEditedOutOfTheFilterOfAnotherDimension() {
        val frame = MutableColumnStoreDataFrame(
            columnStoreOf(
                "c" to dataColumnOf(String::class, listOf("a", "b", "a", "b")),
                "d" to dataColumnOf(String::class, listOf("p", "p", "q", "q")),
            )
        )
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val c = subset.categories("c")
        subset.categories("d").filterExact("p")
        frame.setValueAt(0, "d", "q")
        assertEquals(listOf(1), subset.rows().toList())
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (0.0 to 2.0), "b" to (1.0 to 2.0)), counts(c))
        assertEquals(setOf<Any?>("b"), c.activeBins!!.toSet())
    }

    /** A group made before an edit gives the values after it, those of a column that is not binned too. */
    @Test
    fun aGroupFollowsTheEdits() {
        val frame = small()
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val c = subset.categories("c")
        val sums = c.getGroup(SumReducer(frame, "x"))
        subset.getOrdinalDimension("x").filterRange(0.0, 0.5)
        assertEquals(listOf(0.1, 0.2), listOf(sums.getValue("a"), sums.getValue("b")).map { (it * 10 + 0.5).toInt() / 10.0 })
        frame.setValueAt(0, "x", 0.4)
        assertEquals(listOf(0.4, 0.2), listOf(sums.getValue("a"), sums.getValue("b")).map { (it * 10 + 0.5).toInt() / 10.0 })
        assertEquals(0.6, sums.activeSumValue, 1e-9)
        assertEquals(2.3, sums.sumValue, 1e-9)
        assertEquals(0.4, sums.activeMaxValue, 1e-9)
    }

    /** A group asked for while another dimension filters counts the rows it keeps, as the bins do. */
    @Test
    fun aGroupMadeWhileAnotherDimensionFilters() {
        val subset = SubsetDataFrame<Int, String, Any?>(small())
        val c = subset.categories("c")
        val range = subset.getOrdinalDimension("x")
        range.filterRange(0.0, 0.15)
        val rows = c.getGroup(DefaultReducer())
        assertEquals(listOf(1.0, 0.0), listOf(rows.getValue("a"), rows.getValue("b")))
        assertEquals(1.0, rows.activeSumValue)
        assertEquals(4.0, rows.sumValue)
        range.filterAll()
        assertEquals(listOf(2.0, 2.0), listOf(rows.getValue("a"), rows.getValue("b")))
    }

    /** Other bins while another dimension filters. */
    @Test
    fun theBinsReplacedWhileAnotherDimensionFilters() {
        val subset = SubsetDataFrame<Int, String, Any?>(small())
        val x = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
        val rows = x.getGroup(DefaultReducer())
        subset.categories("c").filterExact("a")
        assertEquals(listOf(1.0, 1.0), listOf(0, 1).map { x.getActiveDensity(it) })
        x.distributionStrategy = FixedDistributionStrategy(10, 0.0, 1.0)
        for (read in 1..2) {
            assertEquals(mapOf(1 to 1.0, 2 to 0.0, 8 to 1.0, 9 to 0.0), listOf(1, 2, 8, 9).associateWith { x.getActiveDensity(it) })
            assertEquals(setOf(1, 8), x.activeBins!!.toSet())
            assertEquals(mapOf(1 to 1.0, 2 to 0.0, 8 to 1.0, 9 to 0.0), listOf(1, 2, 8, 9).associateWith { rows.getValue(it) })
        }
        subset.categories("c").filterExact("b")
        assertEquals(setOf(2, 9), x.activeBins!!.toSet())
        assertEquals(mapOf(1 to 0.0, 2 to 1.0, 8 to 0.0, 9 to 1.0), listOf(1, 2, 8, 9).associateWith { rows.getValue(it) })
    }

    /** Rows added and removed while a category filters. */
    @Test
    fun rowsAddedAndRemovedWhileACategoryFilters() {
        for (timer in listOf(false, true)) {
            val frame = AppendableDataFrame(listOf("c" to String::class, "d" to String::class))
            frame.append(listOf(listOf("a", "p"), listOf("b", "p"), listOf("a", "q"), listOf("b", "q")))
            val subset = SubsetDataFrame<Int, String, Any?>(frame)
            if (timer) subset.setTimer(ImmediateTimer())
            val c = subset.categories("c")
            val d = subset.categories("d")
            val rows = c.getGroup(DefaultReducer())
            fun check(step: String, vararg expected: Pair<String, Pair<Double, Double>>) {
                assertEquals<Map<Any?, Pair<Double, Double>>>(expected.toMap(), counts(c), step)
                assertEquals(expected.associate { it.first to it.second.first }, expected.associate { it.first to rows.getValue(it.first) }, "$step: group")
            }
            d.filterExact("p")
            check("filtered", "a" to (1.0 to 2.0), "b" to (1.0 to 2.0))
            frame.append(listOf(listOf("a", "p"), listOf("z", "q")))
            check("appended", "a" to (2.0 to 3.0), "b" to (1.0 to 2.0), "z" to (0.0 to 1.0))
            d.filterExact("q")
            check("filtered again", "a" to (1.0 to 3.0), "b" to (1.0 to 2.0), "z" to (1.0 to 1.0))
            var removed = 0
            frame.removeWhile { removed++ < 3 }
            check("removed", "a" to (0.0 to 1.0), "b" to (1.0 to 1.0), "z" to (1.0 to 1.0))
            d.filterAll()
            check("not filtered", "a" to (1.0 to 1.0), "b" to (1.0 to 1.0), "z" to (1.0 to 1.0))
        }
    }

    /** Rows added and removed while a range filters: the rows in the range are those of the new rows. */
    @Test
    fun rowsAddedAndRemovedWhileARangeFilters() {
        for (column in listOf("x", "s")) {
            // A range of numbers, and one of texts, found in another way
            val frame = AppendableDataFrame(listOf("x" to Double::class, "s" to String::class, "c" to String::class))
            fun append(vararg values: Double) = frame.append(values.map { listOf(it, it.toString(), if (it < 0.45) "low" else "high") })
            append(0.0, 0.1, 0.2, 0.3, 0.4, 0.5)
            val subset = SubsetDataFrame<Int, String, Any?>(frame)
            val c = subset.categories("c")
            val range = subset.getOrdinalDimension(column)
            fun check(step: String, vararg expected: Double) {
                assertEquals<List<Any?>>(expected.toList(), subset.rows().map { subset.getValueAt(it, "x") }, "$column, $step")
                assertEquals(expected.count { it < 0.45 }.toDouble(), c.getActiveDensity("low"), "$column, $step: low")
                assertEquals(expected.count { it > 0.45 }.toDouble(), c.getActiveDensity("high"), "$column, $step: high")
            }
            fun filter(from: Double, to: Double) = if (column == "x") range.filterRange(from, to) else range.filterRange(from.toString(), to.toString())
            filter(0.25, 0.95)
            check("filtered", 0.3, 0.4, 0.5)
            append(0.9, 0.1)
            check("appended", 0.3, 0.4, 0.5, 0.9)
            var removed = 0
            frame.removeWhile { removed++ < 4 }
            check("removed", 0.4, 0.5, 0.9)
            (range as AbstractDimension<*>).refresh()
            check("refreshed", 0.4, 0.5, 0.9)
            filter(0.05, 0.45)
            check("moved", 0.4, 0.1)
            append(0.2)
            filter(0.05, 0.25)
            check("appended and moved", 0.1, 0.2)
            range.filterAll()
            check("not filtered", 0.4, 0.5, 0.9, 0.1, 0.2)
        }
    }

    /** The column of a range taken away: its range leaves no row out, and can be cleared or used again. */
    @Test
    fun theColumnOfARangeTakenAway() {
        val whole = small()
        val frame = DelegatedDataFrame<Int, String, Any?>(whole)
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val c = subset.categories("c")
        val x = subset.getOrdinalDimension("x")
        x.filterRange(0.0, 0.15)
        frame.setDelegate(columnStoreOf("c" to dataColumnOf(String::class, listOf("a", "b", "b", "b"))))
        assertEquals(4, subset.rowCount)
        assertEquals(null, x.clause)
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (1.0 to 1.0), "b" to (3.0 to 3.0)), counts(c))
        (x as AbstractDimension<*>).refresh()
        x.filterRange(0.0, 0.15)
        assertEquals(4, subset.rowCount)
        frame.setDelegate(whole)
        assertEquals(listOf(0), subset.rows().toList())
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (1.0 to 2.0), "b" to (0.0 to 2.0)), counts(c))
        frame.setDelegate(columnStoreOf("c" to dataColumnOf(String::class, listOf("a", "b", "b", "b"))))
        x.filterAll()
        assertEquals(4, subset.rowCount)
    }

    /** The column of a category taken away: it has no bins and leaves no row out, until the column is there again. */
    @Test
    fun theColumnOfACategoryTakenAway() {
        val whole = small()
        val frame = DelegatedDataFrame<Int, String, Any?>(whole)
        val selection = SimpleSelection<Int>()
        val subset = SubsetDataFrame<Int, String, Any?>(frame, SimpleIndexFilter<Int>(), selection)
        val c = subset.categories("c")
        selection.setSelectedIterable(listOf(0, 2))
        assertEquals(2.0, c.getSelectionDensity("a"))
        val rows = c.getGroup(DefaultReducer())
        c.filterExact("a")
        frame.setDelegate(columnStoreOf("x" to dataColumnOf(Double::class, listOf(0.1, 0.2, 0.8, 0.9))))
        assertEquals(4, subset.rowCount)
        assertEquals(null, c.clause)
        assertEquals(emptyMap(), counts(c))
        assertEquals(0.0, rows.activeMaxValue)
        // Asked by a filter component that is still shown: at the row probed, and for the bins it had
        assertEquals(null, c.getBins(0))
        selection.clearSelection()
        assertEquals(0.0, c.getSelectionDensity("a"))
        assertEquals(listOf(0.0, 0.0), listOf(c.getDensity("a"), c.getActiveDensity("a")))
        subset.getOrdinalDimension("x").filterRange(0.0, 0.5)
        assertEquals(listOf(0, 1), subset.rows().toList())
        frame.setDelegate(whole)
        assertEquals(listOf(0), subset.rows().toList())
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (1.0 to 2.0), "b" to (1.0 to 2.0)), counts(c))
        assertEquals(listOf(1.0, 1.0), listOf(rows.getValue("a"), rows.getValue("b")))
    }

    /** A column that the data frame reads without listing it is not one taken away: its dimensions have bins, and filter. */
    @Test
    fun theColumnsThatAViewHides() {
        fun whole(x: List<Double>, c: List<String>) = columnStoreOf(
            "x" to dataColumnOf(Double::class, x),
            "c" to dataColumnOf(String::class, c),
            "n" to dataColumnOf(Int::class, x.indices.toList()),
        )
        val views = listOf<(DataFrame<Int, String, Any?>) -> DataFrame<Int, String, Any?>>({ it.select("n") }, { it.remove("c", "x") })
        for (view in views) {
            val frame = DelegatedDataFrame<Int, String, Any?>(whole(listOf(0.1, 0.2, 0.8, 0.9), listOf("a", "b", "a", "b")))
            val subset = SubsetDataFrame<Int, String, Any?>(view(frame))
            val c = subset.categories("c")
            val bins = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
            val x = subset.getOrdinalDimension("x")
            c.filterExact("a")
            assertEquals(listOf(0, 2), subset.rows().toList())
            assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (2.0 to 2.0), "b" to (2.0 to 2.0)), counts(c))
            assertEquals(listOf(1.0, 1.0), listOf(bins.getActiveDensity(0), bins.getActiveDensity(1)))
            x.filterRange(0.0, 0.5)
            assertEquals(listOf(0), subset.rows().toList())
            frame.setDelegate(whole(listOf(0.9, 0.1, 0.3), listOf("a", "a", "b")))
            assertEquals(listOf(1), subset.rows().toList())
            assertEquals("c is a, x between 0 and 0.5", subset.clauses.joinToString())
            // Really taken away, without a row first: none of them leaves a row out, and the filters are cleared as any other
            frame.setDelegate(columnStoreOf("n" to dataColumnOf(Int::class, emptyList())))
            assertEquals(0, subset.rowCount)
            frame.setDelegate(columnStoreOf("n" to dataColumnOf(Int::class, listOf(0, 1, 2))))
            assertEquals(3, subset.rowCount)
            assertEquals("", subset.clauses.joinToString())
            assertEquals(emptyMap(), counts(c))
            subset.categories("n").filterExact(2)
            assertEquals(listOf(2), subset.rows().toList())
            c.filterAll()
            subset.categories("n").filterAll()
            assertEquals(3, subset.rowCount)
            frame.setDelegate(whole(listOf(0.9, 0.1, 0.3), listOf("a", "a", "b")))
            assertEquals(listOf(1, 2), subset.rows().toList())
            // The view replaced by a data frame without the column, and without a row
            val replaced = DelegatedDataFrame<Int, String, Any?>(view(whole(listOf(0.1, 0.2, 0.8), listOf("a", "b", "a"))))
            val other = SubsetDataFrame<Int, String, Any?>(replaced)
            other.getOrdinalDimension("x").filterRange(0.0, 0.5)
            other.categories("c").filterExact("a")
            assertEquals(listOf(0), other.rows().toList())
            replaced.setDelegate(columnStoreOf("n" to dataColumnOf(Int::class, emptyList())))
            assertEquals(0, other.rowCount)
            other.categories("n").filterExact(1)
            replaced.setDelegate(columnStoreOf("n" to dataColumnOf(Int::class, listOf(0, 1, 2))))
            assertEquals(listOf(1), other.rows().toList())
        }
    }

    /** A filter on a column that never was fails, rather than leaving no row out; the others go on. */
    @Test
    fun aColumnThatNeverWas() {
        val subset = SubsetDataFrame<Int, String, Any?>(small())
        repeat(2) { assertFails { subset.getCategoricalDimension("nope") } }
        assertFails { subset.getDistributionDimension("nope", FixedDistributionStrategy<Any?>(2, 0.0, 1.0)) }
        subset.getOrdinalDimension("x").filterRange(0.0, 0.5)
        subset.categories("c").filterExact("a")
        assertEquals(listOf(0), subset.rows().toList())
        val frame = AppendableDataFrame(listOf("c" to String::class))
        frame.append(listOf(listOf("a"), listOf("b")))
        val others = SubsetDataFrame<Int, String, Any?>(frame)
        assertFails { others.getOrdinalDimension("nope").filterRange(0.0, 1.0) }
        others.categories("c").filterExact("a")
        frame.append(listOf(listOf("a")))
        assertEquals(listOf(0, 2), others.rows().toList())
        assertEquals("c is a", others.clauses.joinToString())
    }

    /** Bins made for the rows of the moment (a clustering) that fail for a new one: cleared, or replaced, all the same. */
    @Test
    fun aStrategyThatFailsForARow() {
        class ByRow(private vararg val bins: String) : SingleBinningDimension.SingleBinningStrategy<Int, Any?> {
            override fun isBinnable(row: Int) = true
            override fun rowToBin(row: Int): Any? = if (row < bins.size) bins[row] else throw IllegalStateException("no bin for $row")
        }
        for (isCleared in listOf(true, false)) {
            val frame = AppendableDataFrame(listOf("c" to String::class))
            frame.append(listOf(listOf("a"), listOf("b"), listOf("a")))
            val subset = SubsetDataFrame<Int, String, Any?>(frame)
            val c = subset.categories("c")
            val k = subset.getBinningDimension("k", ByRow("k1", "k1", "k2"))
            k.filterExact("k1")
            assertFailsWith<IllegalStateException> { frame.append(listOf(listOf("b"))) }
            if (isCleared) {
                k.filterAll()
                assertEquals(4, subset.rowCount)
            }
            k.binningStrategy = ByRow("k1", "k1", "k2", "k2")
            assertEquals(4, subset.rowCount)
            assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("k1" to (2.0 to 2.0), "k2" to (2.0 to 2.0)), counts(k))
            k.filterExact("k2")
            assertEquals(listOf(2, 3), subset.rows().toList())
            assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (1.0 to 2.0), "b" to (1.0 to 2.0)), counts(c))
            subset.removeDimension(k)
            assertEquals(4, subset.rowCount)
        }
        // Removed while it fails: the rows that it left out come back
        for (timer in listOf(false, true)) {
            val frame = AppendableDataFrame(listOf("c" to String::class))
            frame.append(listOf(listOf("a"), listOf("b"), listOf("a")))
            val output = SimpleIndexFilter<Int>()
            val subset = SubsetDataFrame<Int, String, Any?>(frame, output)
            if (timer) subset.setTimer(ImmediateTimer())
            val k = subset.getBinningDimension("k", ByRow("k1", "k1", "k2"))
            k.filterExact("k1")
            assertFailsWith<IllegalStateException>("timer $timer") { frame.append(listOf(listOf("b"))) }
            subset.removeDimension(k)
            assertEquals(4, subset.rowCount, "timer $timer")
            assertEquals(0, output.filteredCount, "timer $timer")
        }
    }

    /**
     * Bins that fail for a while and then no longer, of which the data frame does not tell: the filter chosen meanwhile
     * and the changes of the others are counted all the same, and so are the selected rows.
     */
    @Test
    fun aStrategyThatFailsForAWhile() {
        for (isFilteredBefore in listOf(true, false)) {
            var fails = false
            val frame = AppendableDataFrame(listOf("c" to String::class, "x" to Double::class))
            frame.append(listOf(listOf("a", 0.1), listOf("b", 0.2), listOf("a", 0.8), listOf("b", 0.9)))
            val selection = SimpleSelection<Int>()
            val subset = SubsetDataFrame<Int, String, Any?>(frame, SimpleIndexFilter<Int>(), selection)
            val c = subset.categories("c")
            val x = subset.getOrdinalDimension("x")
            val k = subset.getBinningDimension("k", object : SingleBinningDimension.SingleBinningStrategy<Int, Any?> {
                override fun isBinnable(row: Int) = true
                override fun rowToBin(row: Int): Any? = if (fails) throw IllegalStateException("no bin for $row") else row % 2
            })
            if (isFilteredBefore) k.filterExact(1)
            fails = true
            // Without a filter, its bins are not asked for yet
            val failure = runCatching { frame.append(listOf(listOf("b", 0.3))) }.exceptionOrNull()
            assertEquals(isFilteredBefore, failure is IllegalStateException)
            k.filterAll()
            assertFailsWith<IllegalStateException> { k.filterExact(1) }
            selection.setSelectedIterable(listOf(0, 1, 2))
            repeat(2) { assertFailsWith<IllegalStateException> { k.getSelectionDensity(0) } }
            fails = false
            assertEquals(listOf(2.0, 1.0), listOf(k.getSelectionDensity(0), k.getSelectionDensity(1)))
            // The other dimensions are told of the selection all the same
            val later = subset.categories("x")
            assertEquals(0.0, later.getSelectionDensity(0.9))
            fails = true
            selection.setSelectedState(3, true)
            assertEquals(1.0, later.getSelectionDensity(0.9))
            fails = false
            assertEquals(listOf(2.0, 2.0), listOf(k.getSelectionDensity(0), k.getSelectionDensity(1)))
            x.filterRange(0.0, 0.85)
            assertEquals(listOf(1), subset.rows().toList())
            assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (0.0 to 2.0), "b" to (1.0 to 3.0)), counts(c))
            assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf(0 to (3.0 to 3.0), 1 to (1.0 to 2.0)), counts(k))
            k.filterAll()
            x.filterAll()
            c.filterExact("a")
            assertEquals(listOf(0, 2), subset.rows().toList())
        }
    }

    /** A range that no dimension counts, as the bins of another filter fail: counted at the next reading, whatever changes next. */
    @Test
    fun aChangeMadeWhileAnotherFilterFails() {
        for (timer in listOf(false, true)) {
            var fails = false
            val subset = SubsetDataFrame<Int, String, Any?>(small())
            if (timer) subset.setTimer(ImmediateTimer())
            val c = subset.categories("c")
            val x = subset.getOrdinalDimension("x")
            val k = subset.getBinningDimension("k", object : SingleBinningDimension.SingleBinningStrategy<Int, Any?> {
                override fun isBinnable(row: Int) = true
                override fun rowToBin(row: Int): Any? = if (fails) throw IllegalStateException("no bin for $row") else row / 3
            })
            assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (2.0 to 2.0), "b" to (2.0 to 2.0)), counts(c))
            fails = true
            k.markDirty()
            assertFailsWith<IllegalStateException>("timer $timer") { k.filterExact(0) }
            assertFailsWith<IllegalStateException>("timer $timer") { x.filterRange(0.15, 1.0) }
            fails = false
            c.filterExact("b")
            assertEquals(listOf(1), subset.rows().toList(), "timer $timer")
            assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (1.0 to 2.0), "b" to (1.0 to 2.0)), counts(c), "timer $timer")
            assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf(0 to (1.0 to 3.0), 1 to (1.0 to 1.0)), counts(k), "timer $timer")
        }
    }

    /** The same of a calculated column that a view hides: it counts as taken away meanwhile, and nothing is missed after. */
    @Test
    fun aHiddenColumnThatFailsForAWhile() {
        var fails = false
        val whole = columnStoreOf("x" to dataColumnOf(Double::class, listOf(0.1, 0.2, 0.8, 0.9)), "n" to dataColumnOf(Int::class, listOf(1, 2, 1, 2)))
            .add("y", Any::class) { if (fails) throw IllegalStateException("fails") else it["n"] }
        val subset = SubsetDataFrame<Int, String, Any?>(whole.remove("y"))
        val y = subset.categories("y")
        val x = subset.getOrdinalDimension("x")
        y.filterExact(1)
        fails = true
        x.filterRange(0.0, 0.5)
        assertEquals(listOf(0), subset.rows().toList())
        fails = false
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf(1 to (1.0 to 2.0), 2 to (1.0 to 2.0)), counts(y))
        x.filterRange(0.0, 0.85)
        assertEquals(listOf(0, 2), subset.rows().toList())
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf(1 to (2.0 to 2.0), 2 to (1.0 to 2.0)), counts(y))
    }

    /** The same of a range over values that fail (a calculated column): it is cleared all the same. */
    @Test
    fun aRangeOverValuesThatFail() {
        var fails = false
        val frame = AppendableDataFrame(listOf("n" to Int::class))
        frame.append(listOf(listOf(1), listOf(2)))
        val subset = SubsetDataFrame<Int, String, Any?>(frame.add("x", Any::class) { if (fails) throw IllegalStateException("fails") else it["n"] })
        val x = subset.getOrdinalDimension("x")
        x.filterRange(2, 3)
        assertEquals(listOf(1), subset.rows().toList())
        fails = true
        assertFails { frame.append(listOf(listOf(3))) }
        x.filterAll()
        assertEquals(3, subset.rowCount)
        assertFails { x.filterRange(2, 3) }
        assertEquals(null, x.from)
        assertEquals(3, subset.rowCount)
        fails = false
        x.filterRange(2, 3)
        assertEquals(listOf(1, 2), subset.rows().toList())
    }

    /** Another data frame below: the rows, the bins and the filters are of its values. */
    @Test
    fun anotherDataFrame() {
        val subset = SubsetDataFrame<Int, String, Any?>(small())
        val c = subset.categories("c")
        subset.getOrdinalDimension("x").filterRange(0.0, 0.5)
        c.filterExact("a")
        subset.setDataFrame(columnStoreOf("x" to dataColumnOf(Double::class, listOf(0.7, 0.3, 0.2)), "c" to dataColumnOf(String::class, listOf("a", "a", "z"))))
        assertEquals(listOf(1), subset.rows().toList())
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (1.0 to 2.0), "z" to (1.0 to 1.0)), counts(c))
    }

    /** A dimension made with its bins has them, and filters by them. */
    @Test
    fun aDimensionMadeWithItsBins() {
        val frame = small()
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val dimension = subset.getBinningDimension("c", object : SingleBinningDimension.SingleBinningStrategy<Int, Any?> {
            override fun isBinnable(row: Int) = true
            override fun rowToBin(row: Int) = frame.getValueAt(row, "c")
        })
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (2.0 to 2.0), "b" to (2.0 to 2.0)), counts(dimension))
        dimension.filterExact("a")
        assertEquals(listOf(0, 2), subset.rows().toList())
    }

    /** The highest value of a group is that of its bins now, never below 0. */
    @Test
    fun theHighestValueOfAGroup() {
        val frame = columnStoreOf(
            "x" to dataColumnOf(Int::class, listOf(0, 0, 0, 1, 1, 2)),
            "c" to dataColumnOf(String::class, listOf("a", "a", "a", "b", "b", "a")),
            "v" to dataColumnOf(Double::class, listOf(5.0, -4.0, 0.0, -2.0, null, -3.0)),
        )
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val c = subset.categories("c")
        val rows = c.getGroup(DefaultReducer())
        val sums = c.getGroup(SumReducer(frame, "v"))
        val x = subset.getOrdinalDimension("x")
        assertEquals(listOf(4.0, 0.0), listOf(rows.maxValue, sums.maxValue))
        for ((range, highest) in listOf((0 to 1) to listOf(3.0, 1.0), (1 to 2) to listOf(2.0, 0.0), (0 to 1) to listOf(3.0, 1.0), (2 to 2) to listOf(1.0, 0.0), (1 to 1) to listOf(2.0, 0.0))) {
            x.filterRange(range.first, range.second)
            assertEquals(highest, listOf(rows.activeMaxValue, sums.activeMaxValue), "$range")
        }
    }

    /** A bin without numbers has a sum of 0, also once every row is back. */
    @Test
    fun theSumOfABinWithoutNumbers() {
        val frame = columnStoreOf(
            "x" to dataColumnOf(Double::class, listOf(0.1, 0.2, 0.8, 0.9)),
            "c" to dataColumnOf(String::class, listOf("a", "b", "a", "b")),
            "v" to dataColumnOf(Double::class, listOf(1.0, null, 3.0, null)),
        )
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        subset.setTimer(ImmediateTimer())
        val sums = subset.categories("c").getGroup(org.molap.subset.SumReducer(frame.getColumn("v")!!))
        val x = subset.getOrdinalDimension("x")
        for ((from, sum) in listOf(0.5 to 3.0, 0.0 to 4.0, 0.5 to 3.0)) {
            if (from == 0.0) x.filterAll() else x.filterRange(from, 1.0)
            assertEquals(listOf(sum, 0.0), listOf(sums.getValue("a"), sums.getValue("b")), "from $from")
        }
    }

    /** The histogram of a column made again with other bins while its range filters, then one of its bars chosen. */
    @Test
    fun aDimensionRemovedAndMadeAgain() {
        val subset = SubsetDataFrame<Int, String, Any?>(small())
        val c = subset.categories("c")
        val first = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
        subset.getOrdinalDimension("x").filterRange(0.0, 0.85)
        subset.removeDimension(first)
        val second = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(4, 0.0, 1.0))
        second.filterExact(0)
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (1.0 to 2.0), "b" to (1.0 to 2.0)), counts(c))
        second.filterAll()
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (2.0 to 2.0), "b" to (1.0 to 2.0)), counts(c))
    }

    /** Its rows come back, and the counts of the others with them, at once or after the next filter. */
    @Test
    fun aDimensionRemovedWhileItFilters() {
        val subset = SubsetDataFrame<Int, String, Any?>(small())
        val c = subset.categories("c")
        val first = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
        first.filterExact(0)
        assertEquals(2, subset.rowCount)
        subset.removeDimension(first)
        assertEquals(listOf(0, 1, 2, 3), subset.rows().toList())
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (2.0 to 2.0), "b" to (2.0 to 2.0)), counts(c))
        subset.getOrdinalDimension("x").filterRange(0.0, 0.85)
        assertEquals(listOf(0, 1, 2), subset.rows().toList())
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (2.0 to 2.0), "b" to (1.0 to 2.0)), counts(c))
    }

    /** Its filter is of no effect any more, whoever still changes it. */
    @Test
    fun aRemovedDimensionFiltersNoMore() {
        val subset = SubsetDataFrame<Int, String, Any?>(small())
        val c = subset.categories("c")
        val first = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
        first.filterExact(0)
        subset.removeDimension(first)
        subset.getOrdinalDimension("x").filterRange(0.0, 0.85)
        for (change in listOf({ first.filterAll() }, { first.filterExact(1) }, { first.filterExact(0) })) {
            change()
            assertEquals(listOf(0, 1, 2), subset.rows().toList())
            assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (2.0 to 2.0), "b" to (1.0 to 2.0)), counts(c))
        }
    }

    /** The filter of another dimension fails when one is added again: it is followed all the same, and filters once that is over. */
    @Test
    fun aDimensionAddedAgainWhileAnotherFails() {
        var fails = false
        fun halves() = object : SingleBinningDimension.SingleBinningStrategy<Int, Any?> {
            override fun isBinnable(row: Int) = true
            override fun rowToBin(row: Int): Any? = if (fails) throw IllegalStateException("fails") else row / 2
        }
        val subset = SubsetDataFrame<Int, String, Any?>(small())
        val y = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
        val half = subset.getBinningDimension("half", halves())
        val x = subset.getOrdinalDimension("x")
        y.filterExact(1)
        subset.removeDimension(y)
        fails = true
        half.binningStrategy = halves()
        assertFailsWith<IllegalStateException> { half.filterExact(1) }
        assertFailsWith<IllegalStateException> { subset.addDimension(y) }
        fails = false
        x.filterRange(0.15, 0.85)
        assertEquals(listOf(2), subset.rows().toList())
        assertEquals(listOf(0.0, 1.0), listOf(0, 1).map { half.getActiveDensity(it) })
        half.filterExact(0)
        assertEquals(0, subset.rowCount)
        y.filterAll()
        assertEquals(listOf(1), subset.rows().toList())
    }

    /** Its filter is in force again, over the rows and the values of now, all is counted and the events tell what changed. */
    @Test
    fun aDimensionAddedAgain() {
        for (mode in Mode.entries) for (meanwhile in listOf("nothing", "a value", "another filter", "its filter", "its bins", "rows", "selection")) {
            val step = "$mode, $meanwhile"
            val frame = AppendableDataFrame(listOf("x" to Double::class, "c" to String::class))
            frame.append(listOf(listOf(0.1, "a"), listOf(0.2, "b"), listOf(0.8, "a"), listOf(0.9, "b")))
            val edited = MutableColumnStoreDataFrame(columnStoreOf("x" to dataColumnOf(Double::class, listOf(0.1, 0.2, 0.8, 0.9)), "c" to dataColumnOf(String::class, listOf("a", "b", "a", "b"))))
            val output = SimpleIndexFilter<Int>()
            val selection = SimpleSelection<Int>()
            val subset = SubsetDataFrame<Int, String, Any?>(if (meanwhile == "rows") frame else edited, output, selection)
            val timer = WaitingTimer()
            val executor = WaitingExecutor()
            when (mode) {
                Mode.Following -> {}
                Mode.AtOnce -> subset.setTimer(ImmediateTimer())
                Mode.Later -> subset.setTimer(timer)
                Mode.Steps -> subset.setExecutor(executor)
            }
            fun settle() { while (executor.step() || timer.fire()) { } }
            val c = subset.categories("c")
            val x = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
            val rows = x.getGroup(DefaultReducer())
            val out = HashSet<Int>()
            output.addFilterListener(object : FilterListener<Int> {
                override fun filterChanged(event: FilterEvent<Int>) {
                    out.addAll(event.filtered)
                    out.removeAll(event.unfiltered.toSet())
                }
            })
            fun told(dimension: Dimension<Int>) = HashSet<Int>().also { others ->
                dimension.addDimensionListener(object : DimensionListener<Int> {
                    override fun dimensionChanged(event: DimensionEvent<Int>) {
                        event.filtered?.let { others.addAll(it) }
                        event.unfiltered?.let { others.removeAll(it.toSet()) }
                    }
                    override fun selectedCountChanged() {}
                })
            }
            val toldC = told(c)
            val toldX = told(x)
            x.filterExact(0)
            c.filterExact("a")
            settle()
            assertEquals(listOf(0), subset.rows().toList(), step)
            subset.removeDimension(x)
            settle()
            assertEquals(listOf(0, 2), subset.rows().toList(), step)
            // The rows of now, those kept by c and those of the bin 0 of x
            var ofC = setOf(0, 2)
            var ofX = setOf(0, 1)
            when (meanwhile) {
                "a value" -> { edited.setValueAt(2, "x", 0.3); ofX = setOf(0, 1, 2) }
                "another filter" -> { c.filterExact("b"); ofC = setOf(1, 3) }
                "its filter" -> { x.filterExact(1); ofX = setOf(2, 3) }
                "its bins" -> { x.distributionStrategy = FixedDistributionStrategy(1, 0.0, 1.0); x.filterExact(0); ofX = setOf(0, 1, 2, 3) }
                "rows" -> {
                    frame.removeFirst(1)
                    settle()
                    // The events after tell the rows left out of others
                    for (told in listOf(out, toldC, toldX)) told.clear()
                    frame.append(listOf(listOf(0.4, "a"), listOf(0.7, "a")))
                    ofC = setOf(1, 3, 4)
                    ofX = setOf(0, 3)
                }
                "selection" -> selection.setSelectedIterable(listOf(1, 3))
            }
            repeat(2) { subset.addDimension(x) }
            settle()
            val all = subset.unfilteredDataFrame.rows().toSet()
            assertEquals((ofC intersect ofX).sorted(), subset.rows().toList(), step)
            assertEquals(all - (ofC intersect ofX), all.filter { output.isFiltered(it) }.toSet(), step)
            fun category(row: Int) = subset.unfilteredDataFrame.getValueAt(row, "c")
            for (bin in listOf("a", "b")) assertEquals(ofX.count { category(it) == bin }.toDouble(), c.getActiveDensity(bin), "$step: $bin of c")
            for (bin in x.bins!!) {
                assertEquals(ofC.count { x.getBin(it) == bin }.toDouble(), x.getActiveDensity(bin), "$step: $bin of x")
                assertEquals(x.getActiveDensity(bin), rows.getValue(bin), "$step: group of $bin of x")
                assertEquals(all.count { x.getBin(it) == bin && selection.isSelected(it) }.toDouble(), x.getSelectionDensity(bin), "$step: selected in $bin of x")
            }
            assertEquals<Set<Int>>(all - (ofC intersect ofX), out, "$step: events of the filter")
            assertEquals<Set<Int>>(all - ofX, toldC, "$step: events of c")
            assertEquals<Set<Int>>(all - ofC, toldX, "$step: events of x")
            // Followed again
            x.filterAll()
            c.filterAll()
            settle()
            assertEquals(all.sorted(), subset.rows().toList(), step)
            for (bin in x.bins!!) assertEquals(x.getDensity(bin), x.getActiveDensity(bin), step)
        }
    }

    /** Without a filter it counts the rows that the others keep, and one whose bins fail is not followed. */
    @Test
    fun aDimensionWithoutAFilterAddedAgain() {
        val subset = SubsetDataFrame<Int, String, Any?>(small())
        val c = subset.categories("c")
        var fails = false
        val k = subset.getBinningDimension("k", object : SingleBinningDimension.SingleBinningStrategy<Int, Any?> {
            override fun isBinnable(row: Int) = true
            override fun rowToBin(row: Int): Any? = if (fails) throw IllegalStateException("no bin for $row") else row / 2
        })
        subset.removeDimension(k)
        c.filterExact("a")
        subset.addDimension(k)
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf(0 to (1.0 to 2.0), 1 to (1.0 to 2.0)), counts(k))
        for (isFiltering in listOf(false, true)) {
            if (isFiltering) k.filterExact(0)
            subset.removeDimension(k)
            fails = true
            assertFailsWith<IllegalStateException> { subset.addDimension(k) }
            c.filterExact("b")
            assertEquals(listOf(1, 3), subset.rows().toList())
            fails = false
            subset.addDimension(k)
            assertEquals(if (isFiltering) listOf(1) else listOf(1, 3), subset.rows().toList())
            assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf(0 to (1.0 to 2.0), 1 to (1.0 to 2.0)), counts(k))
        }
    }

    /** The search box of the subset removed and added again: it searches the same text. */
    @Test
    fun theSearchAddedAgain() {
        val frame = small()
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val c = subset.categories("c")
        val search = subset.getSearchDimension()
        search.search("a", TextIndex.of(frame, listOf("c")))
        assertEquals(listOf(0, 2), subset.rows().toList())
        subset.removeDimension(search)
        assertEquals(4, subset.rowCount)
        subset.addDimension(search)
        assertEquals(listOf(0, 2), subset.rows().toList())
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (2.0 to 2.0), "b" to (0.0 to 2.0)), counts(c))
        assertSame(search, subset.getSearchDimension())
    }

    /** A row left out by its key, removed, and another one that comes under the same key: only the last call leaves rows out. */
    @Test
    fun theRowsLeftOutThatComeBack() {
        val frame = AppendableDataFrame(listOf("x" to Double::class))
        frame.append(List(4) { listOf(it.toDouble()) })
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        subset.setFilteredRows(listOf(1, 3), "a")
        subset.filterRows(listOf(2, 3), "b")
        frame.removeFirst(2)
        assertEquals(listOf(0), subset.rows().toList())
        subset.setFilteredRows(listOf(0), "a")
        assertEquals(listOf(1), subset.rows().toList())
        frame.append(List(3) { listOf(it.toDouble()) })
        // 2 and 3 by the other source
        assertEquals(listOf(1, 4), subset.rows().toList())
        subset.clearFilteredRows("b")
        assertEquals(listOf(1, 2, 3, 4), subset.rows().toList())
        // Those named although they are not there yet are left out once they are
        subset.setFilteredRows(listOf(6), "a")
        frame.append(List(3) { listOf(it.toDouble()) })
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 7), subset.rows().toList())
    }

    /** A column that a view hides, listed and then taken away before the timer of the subset fires: it counts as taken away. */
    @Test
    fun aHiddenColumnListedAndTakenAwayBeforeTheTimer() {
        fun whole(vararg c: String) = columnStoreOf("c" to dataColumnOf(String::class, c.toList()), "n" to dataColumnOf(Int::class, c.indices.toList()))
        val frame = DelegatedDataFrame<Int, String, Any?>(whole().remove("c"))
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val timer = WaitingTimer()
        subset.setTimer(timer)
        val c = subset.categories("c")
        c.filterExact("a")
        timer.fire()
        frame.setDelegate(whole("a", "b"))
        frame.setDelegate(columnStoreOf("n" to dataColumnOf(Int::class, listOf(0, 1, 2))))
        timer.fire()
        assertEquals(3, subset.rowCount)
        assertEquals(null, c.clause)
        assertEquals(emptyMap(), counts(c))
        frame.setDelegate(whole("a", "b"))
        timer.fire()
        assertEquals(listOf(0), subset.rows().toList())
    }

    /**
     * An error stops an append before every dimension was told of it, as it comes from reading a hidden calculated column, and
     * the application catches it: each reading of another dimension is right, whichever comes first.
     */
    @Test
    fun aReadingAfterAnError() {
        val readings = mapOf<String, Pair<Any?, (BinningDimension<Int, Any?>) -> Any?>>(
            "density" to (3.0 to { it.getDensity("a") }),
            "active density" to (3.0 to { it.getActiveDensity("a") }),
            "selected density" to (2.0 to { it.getSelectionDensity("a") }),
            "maximum" to (3.0 to { it.maxDensity }),
            "sum" to (6.0 to { it.sumDensity }),
            "active maximum" to (3.0 to { it.maxActiveDensity }),
            "active sum" to (6.0 to { it.sumActiveDensity }),
            "a new bin" to (true to { (it as CategoricalDimension<Int, *, Any?>).containsBin("n") }),
            "rows" to (listOf(0, 2, 4) to { it.getRows("a")!!.toList() }),
            "bins" to (setOf<Any?>("a", "b", "n") to { it.bins!!.toSet() }),
            "active bins" to (setOf<Any?>("a", "b", "n") to { it.activeBins!!.toSet() }),
        )
        for (hidden in listOf("categories", "range")) for (toldFirst in listOf(true, false)) for ((name, reading) in readings) {
            var fails = false
            val frame = AppendableDataFrame(listOf("x" to Double::class, "c" to String::class))
            frame.append(listOf(listOf(0.1, "a"), listOf(0.2, "b"), listOf(0.8, "a"), listOf(0.9, "b")))
            val view = frame.add("y", Any::class) { if (fails) throw Error("fails") else it["c"] }.remove("y")
            val selection = SimpleSelection<Int>()
            // A listener told before the subset, whose reading is then the one that finds other rows
            var read: () -> Unit = {}
            view.addDataFrameListener(object : DataFrameListener<Int, String> {
                override fun dataFrameChanged(event: DataFrameEvent<Int, String>) = read()
            })
            val subset = SubsetDataFrame<Int, String, Any?>(view, SimpleIndexFilter(), selection)
            if (hidden == "categories") subset.categories("y") else subset.getOrdinalDimension("y")
            val c = subset.categories("c")
            for ((_, before) in readings.values) { val _ = before(c) }
            selection.setSelectedIterable(listOf(0, 4))
            if (toldFirst) read = { val _ = c.bins }
            fails = true
            assertFailsWith<Error> { frame.append(listOf(listOf(0.5, "a"), listOf(0.6, "n"))) }
            fails = false
            assertEquals(reading.first, reading.second(c), "$name, $hidden hidden, told first: $toldFirst")
        }
    }

    /** A range of texts over a column that becomes one of numbers: no row is in it, and it can be cleared. */
    @Test
    fun theColumnOfARangeOfAnotherType() {
        val c = "c" to dataColumnOf(String::class, listOf("a", "b", "a", "b"))
        val frame = DelegatedDataFrame<Int, String, Any?>(columnStoreOf("x" to dataColumnOf(String::class, listOf("0.1", "0.2", "0.8", "0.9")), c))
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val x = subset.getOrdinalDimension("x")
        x.filterRange("0.0", "0.5")
        assertEquals(listOf(0, 1), subset.rows().toList())
        frame.setDelegate(columnStoreOf("x" to dataColumnOf(Double::class, listOf(0.1, 0.2, 0.8, 0.9)), c))
        assertEquals(0, subset.rowCount)
        x.filterAll()
        assertEquals(4, subset.rowCount)
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (2.0 to 2.0), "b" to (2.0 to 2.0)), counts(subset.categories("c")))
    }

    /** The rows are those of the last change, not of the one that the listener was told of. */
    @Test
    fun aListenerOfTheOutputFilterChangesAnotherFilter() {
        val output = SimpleIndexFilter<Int>()
        val subset = SubsetDataFrame<Int, String, Any?>(small(), output, SimpleSelection())
        val c = subset.categories("c")
        var told = false
        output.addFilterListener(object : FilterListener<Int> {
            override fun filterChanged(event: FilterEvent<Int>) {
                if (told) return
                told = true
                subset.getOrdinalDimension("x").filterRange(0.0, 0.5)
            }
        })
        c.filterExact("a")
        assertEquals(listOf(0), subset.rows().toList())
        assertEquals(3, output.filteredCount)
    }

    /** Calls [told] at the first change of the counts that it tells of. */
    private fun once(dimension: Dimension<Int>, told: () -> Unit) {
        var done = false
        dimension.addDimensionListener(object : DimensionListener<Int> {
            override fun dimensionChanged(event: DimensionEvent<Int>) {
                if (!done) { done = true; told() }
            }

            override fun selectedCountChanged() {}
        })
    }

    /** Linked filters: a listener of a dimension changes the filter of another while the others are still to be told. */
    @Test
    fun aListenerChangesAnotherFilterAfterAnEdit() {
        for (edited in listOf("x", "w")) {
            val frame = MutableColumnStoreDataFrame(
                columnStoreOf(
                    "x" to dataColumnOf(Double::class, List(10) { it / 10.0 }),
                    "c" to dataColumnOf(String::class, List(10) { "a" }),
                    "d" to dataColumnOf(String::class, List(10) { if (it % 2 == 0) "p" else "q" }),
                    "w" to dataColumnOf(String::class, List(10) { "w" }),
                )
            )
            val subset = SubsetDataFrame<Int, String, Any?>(frame)
            val x = subset.getOrdinalDimension("x")
            val c = subset.categories("c")
            val d = subset.categories("d")
            val w = subset.categories("w")
            val rows = w.getGroup(DefaultReducer())
            x.filterRange(0.0, 0.95)
            if (edited == "x") frame.setValueAt(9, "x", 0.91) else frame.setValueAt(9, "w", "v")
            once(c) { d.filterExact("p") }
            x.filterRange(0.35, 0.95)
            assertEquals(listOf(4, 6, 8), subset.rows().toList())
            assertEquals(3.0, w.getActiveDensity("w"), "$edited edited")
            assertEquals(3.0, rows.getValue("w"), "$edited edited: group")
            assertEquals(3.0, c.getActiveDensity("a"), "$edited edited")
        }
    }

    /** A listener of a dimension asks for a group of another one, whose rows are leaving or coming back. */
    @Test
    fun aListenerMakesAGroup() {
        for ((from, to) in listOf(0.0 to 0.15, 0.0 to 1.0)) {
            val subset = SubsetDataFrame<Int, String, Any?>(
                columnStoreOf(
                    "x" to dataColumnOf(Double::class, listOf(0.1, 0.2, 0.8, 0.9)),
                    "c" to dataColumnOf(String::class, listOf("a", "b", "a", "b")),
                    "d" to dataColumnOf(String::class, listOf("p", "p", "q", "q")),
                )
            )
            val x = subset.getOrdinalDimension("x")
            val c = subset.categories("c")
            val d = subset.categories("d")
            x.filterRange(0.0, 0.5)
            var group: Group<Int, Any?>? = null
            once(c) { group = d.getGroup(DefaultReducer()) }
            x.filterRange(from, to)
            for (bin in listOf("p", "q")) assertEquals(d.getActiveDensity(bin), group!!.getValue(bin), "$bin in $from to $to")
        }
    }

    /** A listener of the data frame told before the subset reads the counts once the rows are already others. */
    @Test
    fun theCountsReadBeforeTheSubsetIsToldOfTheRows() {
        val frame = AppendableDataFrame(listOf("c" to String::class, "d" to String::class))
        frame.append(List(6) { listOf(if (it % 2 == 0) "a" else "b", if (it < 3) "p" else "q") })
        var c: BinningDimension<Int, Any?>? = null
        frame.addDataFrameListener(object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) {
                c?.let { counts(it) }
            }
        })
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val d = subset.categories("d")
        c = subset.categories("c")
        d.filterExact("q")
        frame.append(listOf(listOf("a", "q")))
        frame.removeFirst(3)
        assertEquals(listOf(0, 1, 2, 3), subset.rows().toList())
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (2.0 to 2.0), "b" to (2.0 to 2.0)), counts(c))
        frame.append(listOf(listOf("a", "p")))
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (2.0 to 3.0), "b" to (2.0 to 2.0)), counts(c))
    }

    /** A reducer that fails once: the counts are made again at the next reading, not taken as they were left. */
    @Test
    fun theCountsAfterAReducerFailed() {
        val frame = small()
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val c = subset.categories("c")
        var fails = false
        val rows = c.getGroup(object : Reducer<Int, Any?> {
            private val counting = DefaultReducer<Int, Any?>()
            override fun getNumber(row: Int): Number? = counting.getNumber(row)
            override fun remove(sums: MutableMap<Any?, Double>, bin: Any?, row: Int): Double = counting.remove(sums, bin, row)
            override fun add(sums: MutableMap<Any?, Double>, bin: Any?, row: Int): Double {
                if (fails) { fails = false; throw IllegalStateException("fails once") }
                return counting.add(sums, bin, row)
            }
        })
        subset.getOrdinalDimension("x").filterRange(0.0, 0.5)
        frame.setValueAt(3, "c", "a")
        fails = true
        assertFailsWith<IllegalStateException> { c.getActiveDensity("a") }
        assertEquals<Map<Any?, Pair<Double, Double>>>(mapOf("a" to (1.0 to 3.0), "b" to (1.0 to 1.0)), counts(c))
        assertEquals(listOf(1.0, 1.0), listOf(rows.getValue("a"), rows.getValue("b")))
    }

    /** How a subset makes the changes of its filters: followed by their rows, with a timer (at once or later), in steps. */
    private enum class Mode { Following, AtOnce, Later, Steps }

    /** A subset with its filters, which can be made again over the same data ([again]). */
    private class Filtered(val frame: DataFrame<Int, String, Any?>, mode: Mode, val selection: SimpleSelection<Int>) {
        private val timer = WaitingTimer()
        private val executor = WaitingExecutor()
        val output = SimpleIndexFilter<Int>()
        val subset = SubsetDataFrame(frame, output, selection).also {
            when (mode) {
                Mode.Following -> {}
                Mode.AtOnce -> it.setTimer(ImmediateTimer())
                Mode.Later -> it.setTimer(timer)
                Mode.Steps -> it.setExecutor(executor)
            }
        }

        /** Makes what waits. */
        fun settle() { while (executor.step() || timer.fire()) { } }

        val x = subset.getOrdinalDimension("x")
        @Suppress("UNCHECKED_CAST")
        val binnings = listOf(
            subset.getCategoricalDimension("c"), subset.getCategoricalDimension("d"),
            subset.getDistributionDimension("y", FixedDistributionStrategy<Any?>(5, 0.0, 1.0)),
        ) as List<BinningDimension<Int, Any?>>
        val rows = binnings.map { it.getGroup(DefaultReducer()) }
        val sums = binnings.map { it.getGroup(SumReducer(frame, "v")) }

        /** The rows left out, as the events of the output filter tell. */
        val toldOut = HashSet<Int>().also { rows ->
            output.addFilterListener(object : FilterListener<Int> {
                override fun filterChanged(event: FilterEvent<Int>) {
                    rows.addAll(event.filtered)
                    rows.removeAll(event.unfiltered.toSet())
                }
            })
        }

        /** The dimensions not told of a change of the other filters since the last edit, which the next one includes. */
        val untold = HashSet<Any>()

        /** The rows left out by the other filters, as the events of each dimension tell. */
        val told = binnings.map { dimension ->
            HashSet<Int>().also { others ->
                dimension.addDimensionListener(object : DimensionListener<Int> {
                    override fun dimensionChanged(event: DimensionEvent<Int>) {
                        event.filtered?.let { others.addAll(it) }
                        event.unfiltered?.let { others.removeAll(it.toSet()) }
                        if (event.filtered != null || event.unfiltered != null) untold.remove(dimension)
                    }

                    override fun selectedCountChanged() {}
                })
            }
        }

        fun again() = Filtered(frame, Mode.Following, selection).also { other ->
            val from = x.from
            val to = x.to
            if (from != null && to != null) other.x.filterRange(from, to)
            for ((k, dimension) in binnings.withIndex()) {
                other.binnings[k].inverseFilter = dimension.inverseFilter
                if (dimension.filterExact!!.isActive) other.binnings[k].filterExactIterable(dimension.filterExact!!.toList())
            }
        }
    }

    private fun compare(step: String, a: Filtered) {
        val b = a.again()
        assertEquals(b.subset.rows().toList(), a.subset.rows().toList(), "$step: rows")
        for ((k, y) in b.binnings.withIndex()) {
            val x = a.binnings[k]
            // The active bins first: what is read first must not matter
            if (step.length % 2 == 0) assertEquals(y.activeBins!!.toSet(), x.activeBins!!.toSet(), "$step: active bins of ${x.name}")
            assertEquals(y.sumActiveDensity, x.sumActiveDensity, "$step: rows kept by the others than ${x.name}")
            assertEquals(y.maxActiveDensity, x.maxActiveDensity, "$step: highest active bin of ${x.name}")
            assertEquals(y.bins!!.toSet(), x.bins!!.toSet(), "$step: bins of ${x.name}")
            assertEquals(y.activeBins!!.toSet(), x.activeBins!!.toSet(), "$step: active bins of ${x.name}")
            assertEquals(b.sums[k].sumValue, a.sums[k].sumValue, 1e-6, "$step: sum of ${x.name}")
            assertEquals(b.sums[k].activeSumValue, a.sums[k].activeSumValue, 1e-6, "$step: active sum of ${x.name}")
            assertEquals(y.maxActiveDensity, a.rows[k].activeMaxValue, "$step: highest of the group of ${x.name}")
            assertEquals(y.bins!!.maxOf { b.sums[k].getValue(it) }, a.sums[k].activeMaxValue, 1e-6, "$step: highest sum of ${x.name}")
            for (bin in y.bins!!) {
                assertEquals(y.getDensity(bin), x.getDensity(bin), "$step: ${x.name} at $bin")
                assertEquals(y.getFilterDensity(bin), x.getFilterDensity(bin), "$step: left out of ${x.name} at $bin")
                assertEquals(y.getSelectionDensity(bin), x.getSelectionDensity(bin), "$step: selected of ${x.name} at $bin")
                assertEquals(y.getActiveDensity(bin), a.rows[k].getValue(bin), "$step: group of ${x.name} at $bin")
                assertEquals(b.sums[k].getValue(bin), a.sums[k].getValue(bin), 1e-6, "$step: sums of ${x.name} at $bin")
            }
        }
    }

    private fun run(seed: Int, mode: Mode, read: Int, linked: Boolean = false) {
        val n = 80
        val random = Random(seed)
        fun category() = if (random.nextInt(12) == 0) null else "c" + random.nextInt(5)
        fun number() = if (random.nextInt(15) == 0) null else random.nextDouble()
        val frame = MutableColumnStoreDataFrame(
            columnStoreOf(
                "x" to dataColumnOf(Double::class, List(n) { random.nextDouble() }),
                "c" to dataColumnOf(String::class, List(n) { category() }),
                "d" to dataColumnOf(String::class, List(n) { category() }),
                "y" to dataColumnOf(Double::class, List(n) { number() }),
                "v" to dataColumnOf(Double::class, List(n) { number() }),
            )
        )
        val a = Filtered(frame, mode, SimpleSelection())
        if (linked) link(a, Random(seed + 1000))
        for (step in 0 until 150) {
            val op = random.nextInt(11)
            when (op) {
                0, 1 -> frame.setValueAt(random.nextInt(n), if (op == 0) "c" else "d", category())
                2 -> frame.setValueAt(random.nextInt(n), "y", number())
                3 -> frame.setValueAt(random.nextInt(n), "v", number())
                // As the axes do: the range filters again once its values changed
                4 -> { frame.setValueAt(random.nextInt(n), "x", random.nextDouble()); (a.x as AbstractDimension<*>).refresh() }
                5 -> { val from = random.nextDouble(); a.x.filterRange(from, from + random.nextDouble()) }
                6 -> a.x.filterAll()
                7, 8 -> a.binnings[op - 7].filterExactIterable(List(random.nextInt(1, 4)) { category() }.distinct())
                9 -> a.binnings.random(random).let { if (random.nextBoolean()) it.filterAll() else it.inverseFilter = !it.inverseFilter }
                10 -> a.selection.setSelectedState(random.nextInt(n), random.nextBoolean())
            }
            if (op <= 4) a.untold.addAll(a.binnings)
            // Read after each step, or now and then: several changes are then followed by one reading
            if (random.nextInt(read) != 0) continue
            a.settle()
            val at = "seed $seed, $mode, step $step, op $op"
            compare(at, a)
            assertEquals<Set<Int>>((0 until n).filter { a.output.isFiltered(it) }.toSet(), a.toldOut, "$at: events of the output filter")
            for ((k, dimension) in a.binnings.withIndex()) {
                if (dimension in a.untold) continue
                val others = (listOf<Dimension<Int>>(a.x) + a.binnings).filter { it !== dimension }
                assertEquals<Set<Int>>((0 until n).filter { row -> others.any { it.isFilteredAt(row) } }.toSet(), a.told[k], "$at: events of ${dimension.name}")
            }
        }
        a.settle()
        compare("seed $seed, $mode, at the end", a)
    }

    /** Listeners that, now and then, change another filter, read the counts of the others or make groups of them. */
    private fun link(a: Filtered, random: Random) {
        var nested = false
        for (dimension in a.binnings) dimension.addDimensionListener(object : DimensionListener<Int> {
            override fun dimensionChanged(event: DimensionEvent<Int>) {
                if (nested || random.nextInt(4) != 0) return
                nested = true
                val other = a.binnings.filter { it !== dimension }.random(random)
                when (random.nextInt(4)) {
                    0 -> other.filterAll()
                    1 -> other.filterExact(other.bins!!.toList().random(random))
                    // (The group first: in steps, the counts read after an edit are those of then until the group is made)
                    2 -> other.getGroup(DefaultReducer()).getValue(other.bins!!.first()).let { assertEquals(it, other.getActiveDensity(other.bins!!.first())) }
                    3 -> counts(other)
                }
                nested = false
            }

            override fun selectedCountChanged() {}
        })
    }

    @Test
    fun sameAsASubsetMadeAnewWithLinkedFilters() {
        for (seed in 1..5) for (mode in Mode.entries) for (read in listOf(1, 5)) run(seed, mode, read, linked = true)
    }

    @Test
    fun sameAsASubsetMadeAnew() {
        for (seed in 1..5) for (mode in Mode.entries) for (read in listOf(1, 5)) run(seed, mode, read)
    }
}
