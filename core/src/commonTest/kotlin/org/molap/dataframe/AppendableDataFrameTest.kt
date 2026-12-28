/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.filter.SimpleIndexFilter
import org.molap.selection.SimpleSelection
import org.molap.subset.SubsetDataFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Rows appended, and new values of the same rows passed on as such (live data). */
class AppendableDataFrameTest {
    @Test
    fun appendedRowsAreAnnounced() {
        val frame = AppendableDataFrame(listOf("id" to String::class, "value" to Double::class))
        val events = ArrayList<DataFrameEvent<Int, String>>()
        frame.addDataFrameListener(object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) {
                events += event
            }
        })
        frame.append(listOf(listOf("a", 1.0), listOf("b", 2.0)))
        frame.append(listOf(listOf("c", 3.0)))
        assertEquals(3, frame.rowCount)
        assertEquals("c", frame.getValueAt(2, "id"))
        assertEquals(DataFrameEvent.Kind.Appended, events.last().kind)
        assertEquals(listOf(2), events.last().affectedRows!!.toList())
    }

    @Test
    fun newValuesOfTheSameRowsStayValuesThroughDelegatesAndSubsets() {
        val first = AppendableDataFrame(listOf("id" to String::class, "value" to Double::class)).also {
            it.append(listOf(listOf("a", 1.0), listOf("b", 2.0)))
        }
        val second = AppendableDataFrame(listOf("id" to String::class, "value" to Double::class)).also {
            it.append(listOf(listOf("a", 10.0), listOf("b", 20.0)))
        }
        val delegated = DelegatedDataFrame<Int, String, Any?>(first)
        val subset = SubsetDataFrame(delegated, SimpleIndexFilter(), SimpleSelection())
        val structure = ArrayList<Boolean>()
        subset.addDataFrameListener(object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) {
                structure += event.isStructureChanged
            }
        })
        delegated.setDelegate(second, structureChanged = false)
        assertEquals(listOf(false), structure, "new values, not new rows")
        assertEquals(20.0, subset.getValueAt(1, "value"))
        delegated.setDelegate(first)
        assertTrue(structure.last(), "a structure change stays one")
    }

    @Test
    fun theOldestRowsRemovedAreAnnounced() {
        val frame = AppendableDataFrame(listOf("t" to Int::class))
        frame.append((0 until 10).map { listOf(it) })
        var event: DataFrameEvent<Int, String>? = null
        frame.addDataFrameListener(object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(e: DataFrameEvent<Int, String>) {
                event = e
            }
        })
        frame.removeWhile { (frame.getValueAt(it, "t") as Int) < 4 }
        assertEquals(6, frame.rowCount)
        assertEquals(4, frame.getValueAt(0, "t"))
        assertEquals(DataFrameEvent.Kind.Removed, event!!.kind)
        assertEquals((0 until 4).toList(), event.affectedRows!!.toList())
        assertTrue(event.isStructureChanged)
    }
}
