/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.MultiKey
import kotlin.test.Test
import kotlin.test.assertEquals

/** Rows of equal keys left out by [MutableDataFrame.reindexRowsUsingColumns]: those after them keep their own values. */
class ReIndexedDataFrameTest {
    private val table = MutableColumnStoreDataFrame(columnStoreOf(
        "a" to dataColumnOf(String::class, listOf("p", "p", "q", "r")),
        "v" to DoubleColumn(doubleArrayOf(1.0, 2.0, 3.0, 4.0)),
    ))
    private val byA = table.reindexRowsUsingColumns("a")

    @Test
    fun rowAddressesArePositions() {
        assertEquals(listOf<MultiKey?>(MultiKey("p"), MultiKey("q"), MultiKey("r")), byA.rows().toList())
        assertEquals(listOf(0, 1, 2), byA.rows().map { byA.getRowAddress(it) })
        assertEquals<List<Any?>>(listOf(1.0, 3.0, 4.0), byA.rows().map { byA.getValueAt(it, "v") })
        assertEquals<List<Any?>>(listOf(1.0, 3.0, 4.0), byA.readValues("v").toList())
        // a view that holds its values by position
        val doubled = byA.withComputedColumn("double", Double::class) { df -> DoubleColumn(DoubleArray(df.rowCount) { 2 * (df.readValues("v")[it] as Double) }) }
        assertEquals<List<Any?>>(listOf(2.0, 6.0, 8.0), doubled.rows().map { doubled.getValueAt(it, "double") })
    }

    /** By the values of one column, rather than by keys of several ([MultiKey]). */
    @Test
    fun usingOneColumn() {
        val byV = table.reindexRowsUsingColumn("v")
        assertEquals(4, byV.rowCount)
        assertEquals<List<Any?>>(listOf(1.0, 2.0, 3.0, 4.0), byV.rows().toList())
        assertEquals<Any?>("q", byV.getValueAt(3.0, "a"))
        val byValueOfA = table.reindexRowsUsingColumn("a")
        assertEquals<List<Any?>>(listOf("p", "q", "r"), byValueOfA.rows().toList())
        assertEquals<List<Any?>>(listOf(1.0, 3.0, 4.0), byValueOfA.rows().map { byValueOfA.getValueAt(it, "v") })
    }

    @Test
    fun changesTheRowOfTheKey() {
        byA.setValueAt(MultiKey("q"), "v", 30.0)
        assertEquals<List<Any?>>(listOf(1.0, 2.0, 30.0, 4.0), table.rows().map { table.getValueAt(it, "v") })
        assertEquals<Any?>(30.0, byA.getValueAt(MultiKey("q"), "v"))
        // none left out any more: addresses and positions the same again
        table.setValueAt(1, "a", "s")
        assertEquals<List<Any?>>(listOf(1.0, 2.0, 30.0, 4.0), byA.rows().map { byA.getValueAt(it, "v") })
        assertEquals(1, byA.getRowAddress(MultiKey("s")))
    }
}
