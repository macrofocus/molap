/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.DelegatedDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.filter.SimpleIndexFilter
import org.molap.selection.SimpleSelection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A full stack stops a change anywhere, and the application catches the error: the counts are right when they are read
 * next, and the rows after the next change. On the JVM only: elsewhere a full stack is not always an error that a test can
 * catch.
 */
class FullStackTest {
    private fun rows(n: Int) = columnStoreOf(
        "category" to dataColumnOf(String::class, List(n) { "abc"[it % 3].toString() }), "number" to dataColumnOf(Double::class, List(n) { it.toDouble() })
    )

    private inner class Example {
        val frame = DelegatedDataFrame<Int, String, Any?>(rows(12))
        val output = SimpleIndexFilter<Int>()
        val selection = SimpleSelection<Int>()
        val subset = SubsetDataFrame<Int, String, Any?>(frame, output, selection)
        val category = subset.getCategoricalDimension("category")
        val group = category.getGroup(DefaultReducer())
        val range = subset.getOrdinalDimension("number")

        init {
            range.filterRange(2.0, 9.0)
            category.filterExact("a", "b")
            category.getSelectionDensity("a")
        }

        private fun binOf(row: Int) = frame.getValueAt(row, "category")
        private fun inRange(row: Int) = range.from.let { from -> from == null || row >= from as Double && row <= range.to as Double }

        /** The counts of the filters that are chosen now: whether the change was made or not, it is not made by half. */
        fun checkCounts(message: String) {
            // Stopped before the subset was told of the rows added: the bins notice them. Else the densities, read first, are to
            // notice by themselves that the change was stopped
            if (!subset.isHalfway) category.bins
            for (bin in listOf("a", "b", "c")) {
                val rows = frame.rows().filter { binOf(it) == bin }
                assertEquals(rows.size.toDouble(), category.getDensity(bin), "$message, all of $bin")
                val kept = rows.count { inRange(it) && !output.inputFilter.isFiltered(it) }.toDouble()
                assertEquals(kept, category.getActiveDensity(bin), "$message, $bin")
                assertEquals(kept, group.getValue(bin), "$message, group of $bin")
                assertEquals(rows.count { selection.isSelected(it) }.toDouble(), category.getSelectionDensity(bin), "$message, $bin selected")
            }
        }

        fun checkRows(message: String) {
            val filter = category.filterExact!!
            val rows = frame.rows().filter { inRange(it) && !output.inputFilter.isFiltered(it) && (!filter.isActive || filter.isSelected(binOf(it))) }
            assertEquals(rows, subset.rows().toList(), message)
            assertEquals(rows, frame.rows().filter { !output.isFiltered(it) }, message)
        }
    }

    /** Does [change] where the stack has room for about [left] more calls; the calls that fit from here on. */
    private fun withCallsLeft(left: Int, change: () -> Unit): Int {
        val calls = try {
            withCallsLeft(left, change)
        } catch (e: StackOverflowError) {
            0
        }
        if (calls == left) change()
        return calls + 1
    }

    /** The [change] stopped with room for 1 to 160 calls left. */
    private fun stopped(name: String, change: Example.() -> Unit) {
        var stopped = 0
        var failure: Throwable? = null
        Thread(null, {
            failure = runCatching {
                for (left in 1..160) for (reading in listOf(true, false)) {
                    val example = Example()
                    var full = false
                    withCallsLeft(left) {
                        try {
                            example.change()
                        } catch (e: StackOverflowError) {
                            full = true
                        }
                    }
                    if (full) stopped++
                    val message = "$name with $left calls left"
                    if (reading) example.checkCounts(message)
                    example.range.filterRange(3.0, 7.0)
                    example.checkRows("$message, then another change")
                    example.checkCounts("$message, then another change")
                }
            }.exceptionOrNull()
        }, "small stack", 256L * 1024).apply { start(); join() }
        failure?.let { throw it }
        assertTrue(stopped > 0, "$name was never stopped")
    }

    @Test
    fun aRange() = stopped("a range") { range.filterRange(5.0, 11.0) }

    @Test
    fun aRangeCleared() = stopped("no range") { range.filterAll() }

    @Test
    fun theBins() = stopped("the bins") { category.filterExact("c") }

    @Test
    fun theRowsLeftOut() = stopped("the rows left out") { subset.setFilteredRows(listOf(4, 6), "source") }

    @Test
    fun rowsAdded() {
        val more = rows(14)
        stopped("rows added") { frame.setDelegate(more) }
    }
}
