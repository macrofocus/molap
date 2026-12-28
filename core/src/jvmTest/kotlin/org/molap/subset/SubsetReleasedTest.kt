/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.AppendableDataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import org.molap.filter.SimpleIndexFilter
import org.molap.selection.SimpleSelection
import java.lang.ref.WeakReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a [SubsetDataFrame] and its dimensions listen to does not keep them, once they are no longer used. */
class SubsetReleasedTest {
    private fun frame() = AppendableDataFrame(listOf("x" to Double::class)).also { it.append(List(4) { listOf(it / 4.0) }) }

    /** Whether [reference] is cleared by the garbage collector. */
    private fun collected(reference: WeakReference<*>): Boolean {
        repeat(40) {
            System.gc()
            if (reference.get() == null) return true
            Thread.sleep(20)
        }
        return false
    }

    /** The subset follows the data frame given last, and only that one; none of them keeps it. */
    @Test
    fun aSubsetGivenAnotherDataFrame() {
        val frames = List(3) { frame() }
        fun follow(): WeakReference<*> {
            val subset = SubsetDataFrame<Int, String, Any?>(frames[0])
            var told = 0
            subset.addDataFrameListener(object : DataFrameListener<Int, String> {
                override fun dataFrameChanged(event: DataFrameEvent<Int, String>) { told++ }
            })
            for (frame in frames) subset.setDataFrame(frame)
            told = 0
            for (frame in frames.take(2)) frame.append(listOf(listOf(0.5)))
            assertEquals(0, told)
            assertEquals(4, subset.rowCount)
            frames[2].append(listOf(listOf(0.5)))
            assertEquals(5, subset.rowCount)
            return WeakReference(subset)
        }
        assertTrue(collected(follow()))
        assertEquals(listOf(5, 5, 5), frames.map { it.rowCount })
    }

    /** A dimension removed is not kept by the subset, nor by the selection. */
    @Test
    fun aDimensionRemoved() {
        val selection = SimpleSelection<Int>()
        val subset = SubsetDataFrame<Int, String, Any?>(frame(), SimpleIndexFilter(), selection)
        fun removed(): WeakReference<*> {
            val x = subset.getDistributionDimension("x", FixedDistributionStrategy<Any?>(2, 0.0, 1.0))
            x.filterExact(0)
            selection.setSelectedElement(1)
            subset.removeDimension(x)
            return WeakReference(x)
        }
        assertTrue(collected(removed()))
        assertEquals(4, subset.rowCount)
        assertEquals(1, selection.selectedCount)
    }
}
