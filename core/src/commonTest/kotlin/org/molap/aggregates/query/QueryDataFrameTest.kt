/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.getMax
import org.molap.dataframe.getMin
import org.molap.dataframe.getSum
import org.molap.dataframe.withComputedColumn
import org.molap.index.MultiKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The groups of a query found by the values of their columns ([QueryDataFrame.reindexRowsUsingColumns]). */
class QueryDataFrameTest {
    private fun store(): ColumnStoreDataFrame<Int, String> = columnStoreOf(
        "a" to dataColumnOf(String::class, listOf("p", "p", "q", "r")),
        "b" to IntColumn(intArrayOf(1, 2, 1, 1)),
        "v" to DoubleColumn(doubleArrayOf(1.0, 2.0, 3.0, 4.0)),
    )

    private fun groups(df: DataFrame<Int, String, Any?>, vararg levels: String): QueryDataFrame<*> =
        df.aggregate(df.getSum("v")!!).drillDown(*levels) as QueryDataFrame<*>

    private fun DataFrame<MultiKey, String?, *>.sum(vararg key: Any?): Any? = getValueAt(MultiKey(*key), "Sum(v)")

    @Test
    fun groupsFoundByTheirValues() {
        val byValues = groups(store(), "a", "b").reindexRowsUsingColumns("a", "b")
        assertEquals(listOf(MultiKey("p", 1), MultiKey("p", 2), MultiKey("q", 1), MultiKey("r", 1)), byValues.rows().toList())
        assertEquals<Any?>(1.0, byValues.sum("p", 1))
        assertEquals<Any?>(2.0, byValues.sum("p", 2))
        assertEquals<Any?>(3.0, byValues.sum("q", 1))
        assertEquals<Any?>("q", byValues.getValueAt(MultiKey("q", 1), "a"))
        assertEquals(2, byValues.getRowAddress(MultiKey("q", 1)))
        // no such group
        assertFalse(byValues.rowIndex.contains(MultiKey("q", 2)))
        assertEquals<Any?>(null, byValues.sum("q", 2))
    }

    /** The values of the key in the order of the columns given, whatever that of the levels. */
    @Test
    fun keyInTheOrderOfTheColumns() {
        val byValues = groups(store(), "a", "b").reindexRowsUsingColumns("b", "a")
        assertEquals<Any?>(2.0, byValues.sum(2, "p"))
        assertEquals<Any?>(null, byValues.sum("p", 2))
    }

    /** Groups of equal keys: the first is found, the others left out, and those after them keep their own values. */
    @Test
    fun equalKeysGiveTheFirstGroup() {
        val byA = groups(store(), "a", "b").reindexRowsUsingColumns("a")
        assertEquals(3, byA.rowCount)
        assertEquals(listOf(MultiKey("p"), MultiKey("q"), MultiKey("r")), byA.rows().toList())
        assertEquals<Any?>(1.0, byA.sum("p"))
        assertEquals<Any?>(3.0, byA.sum("q"))
        assertEquals<Any?>(4.0, byA.sum("r"))
        assertEquals<List<Any?>>(listOf(1.0, 3.0, 4.0), (0 until byA.rowCount).map { byA.getValueAt(byA.getRowKey(it), "Sum(v)") })
    }

    /** The views made of the reindexed groups hold their values by position: that of the key, equal keys left out. */
    @Test
    fun rowAddressesArePositions() {
        val byA = groups(store(), "a", "b").reindexRowsUsingColumns("a")
        assertEquals(listOf(0, 1, 2), byA.rows().map { byA.getRowAddress(it) })
        val doubled = byA.withComputedColumn("double", Double::class) { df ->
            DoubleColumn(DoubleArray(df.rowCount) { 2 * (df.getValueAt(df.getRowKey(it), "Sum(v)") as Double) })
        }
        assertEquals<List<Any?>>(listOf(2.0, 6.0, 8.0), doubled.rows().map { doubled.getValueAt(it, "double") })
    }

    /** An aggregation with the name of a level, or of another aggregation, is a column too. */
    @Test
    fun aggregationsOfTheSameName() {
        val df = store()
        val byA = df.aggregate(df.getSum("v")!!.`as`("a"), df.getMax("v").`as`("m"), df.getMin("v").`as`("m")).drillDown("a")
        assertEquals(listOf<String?>("a", "a (2)", "m", "m (2)"), byA.columns().toList())
        assertEquals<List<Any?>>(listOf("p", 3.0, 2.0, 1.0), byA.columns().map { byA.getValueAt(byA.getRowKey(0), it) })
    }

    @Test
    fun followsTheData() {
        val table = MutableColumnStoreDataFrame(store())
        val byValues = groups(table, "a", "b").reindexRowsUsingColumns("a", "b")
        assertEquals<Any?>(3.0, byValues.sum("q", 1))
        table.setValueAt(2, "v", 30.0)
        assertEquals<Any?>(30.0, byValues.sum("q", 1))
        table.setValueAt(2, "b", 5)
        assertEquals<Any?>(null, byValues.sum("q", 1))
        assertEquals<Any?>(30.0, byValues.sum("q", 5))
    }
}
