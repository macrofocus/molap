/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.test.assertFailsWith
import kotlin.test.Test
import kotlin.test.assertEquals

/** A [WrappedDataFrame] passes on the changes of the data frame it wraps to its own listeners. */
class WrappedDataFrameTest {
    @Test
    fun passesOnTheChangesOfItsSource() {
        val source = MutableColumnStoreDataFrame(columnStoreOf("a" to IntColumn(intArrayOf(1, 2, 3))))
        val wrapped = WrappedDataFrame(source)
        wrapped.addOriginalColumns()
        val events = ArrayList<DataFrameEvent<Int, String>>()
        val listener = object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) {
                events.add(event)
            }
        }
        wrapped.addDataFrameListener(listener)
        source.setValueAt(1, "a", 20)
        assertEquals(1, events.size)
        assertEquals(listOf("a"), events[0].affectedColumns?.toList())
        assertEquals(20, wrapped.getValueAt(1, "a"))
        assertEquals(listOf<Any?>(1, 20, 3), wrapped.readValues("a").toList())
    }

    /** Another data frame wrapped: its rows, the calculated columns over them, and its changes. */
    @Test
    fun anotherDataFrame() {
        val first = MutableColumnStoreDataFrame(columnStoreOf("a" to IntColumn(intArrayOf(1, 2, 3))))
        val second = MutableColumnStoreDataFrame(columnStoreOf("a" to IntColumn(intArrayOf(10, 20))))
        val wrapped = WrappedDataFrame(first)
        wrapped.addOriginalColumns()
        wrapped.addDerivedColumn(WrappedDataFrame.SumColumn("sum", "a", "a"))
        var told = 0
        val listener = object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) {
                told++
            }
        }
        wrapped.addDataFrameListener(listener)
        assertEquals(3, wrapped.rowCount)
        wrapped.setDataFrame(second)
        assertEquals(1, told)
        assertEquals(second, wrapped.dataFrame)
        assertEquals(listOf<Any?>(10, 20), wrapped.readValues("a").toList())
        assertEquals(listOf(20.0, 40.0), wrapped.readValues("sum").map { (it as Number).toDouble() })
        second.setValueAt(0, "a", 11)
        assertEquals(2, told)
        assertEquals(11, wrapped.getValueAt(0, "a"))
        first.setValueAt(0, "a", 5)
        assertEquals(2, told)
    }

    /** A listener that fails does not keep the others from being told. */
    @Test
    fun aListenerThatFails() {
        val source = MutableColumnStoreDataFrame(columnStoreOf("a" to IntColumn(intArrayOf(1, 2, 3))))
        var told = 0
        source.addDataFrameListener(object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) = throw IllegalStateException("fails")
        })
        source.addDataFrameListener(object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) {
                told++
            }
        })
        assertFailsWith<IllegalStateException> { source.setValueAt(0, "a", 5) }
        assertEquals(1, told)
    }

    /** A change names the calculated columns too, which may be computed from the one changed, themselves or by another. */
    @Test
    fun aChangeNamesTheCalculatedColumns() {
        class Sum(key: String, val of: String, override val computedFrom: Collection<String>?) : WrappedDataFrame.DerivedColumn<Int, String, Any?>(key, Int::class) {
            override fun getValue(dataFrame: WrappedDataFrame<Int, String, Any?>, r: Int): Any = dataFrame.getValueAt(r, of) as Int + 1
        }
        val source = MutableColumnStoreDataFrame(columnStoreOf("a" to dataColumnOf(1, 2), "b" to dataColumnOf(3, 4)))
        val wrapped = WrappedDataFrame<Int, String, Any?>(source)
        wrapped.addOriginalColumns()
        wrapped.addDerivedColumn(Sum("twice", "once", listOf("once")))
        wrapped.addDerivedColumn(Sum("once", "a", listOf("a")))
        wrapped.addDerivedColumn(Sum("other", "b", listOf("b")))
        wrapped.addDerivedColumn(Sum("any", "a", null))
        val named = ArrayList<Set<String>?>()
        val listener = object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) { named.add(event.affectedColumns?.toSet()) }
        }
        wrapped.addDataFrameListener(listener)
        source.setValueAt(0, "a", 5)
        source.setValueAt(0, "b", 5)
        assertEquals(listOf<Set<String>?>(setOf("a", "once", "twice", "any"), setOf("b", "other", "any")), named)
    }
}
