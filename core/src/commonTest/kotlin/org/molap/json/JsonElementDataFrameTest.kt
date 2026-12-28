/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class JsonElementDataFrameTest {
    private val text = """
        [
          {"name": "Zurich", "population": 421878, "capital": false, "tags": ["a", 1]},
          {"name": "Bern", "population": 133883.5, "capital": true, "extra": {"x": 1}},
          {"name": "Geneva", "population": null, "capital": "no"},
          {"population": 5}
        ]
    """.trimIndent()

    @Test
    fun columnsInOrderOfFirstAppearance() {
        val dataFrame = JsonElementDataFrame.parse(text)
        assertEquals(4, dataFrame.rowCount)
        assertContentEquals(listOf("name", "population", "capital", "tags", "extra"), dataFrame.columns().toList())
    }

    @Test
    fun columnTypes() {
        val dataFrame = JsonElementDataFrame.parse(text)
        assertEquals(String::class, dataFrame.getColumnClass("name"))
        assertEquals(Double::class, dataFrame.getColumnClass("population"))
        assertEquals(Any::class, dataFrame.getColumnClass("capital"))
        assertEquals(Array::class, dataFrame.getColumnClass("tags"))
        assertEquals(Map::class, dataFrame.getColumnClass("extra"))
    }

    @Test
    fun values() {
        val dataFrame = JsonElementDataFrame.parse(text)
        assertEquals("Zurich", dataFrame.getValueAt(0, "name"))
        assertEquals(421878.0, dataFrame.getValueAt(0, "population"))
        assertEquals(133883.5, dataFrame.getValueAt(1, "population"))
        assertEquals(true, dataFrame.getValueAt(1, "capital"))
        assertEquals("no", dataFrame.getValueAt(2, "capital"))
        assertNull(dataFrame.getValueAt(2, "population"))
        assertNull(dataFrame.getValueAt(3, "name"))
        assertContentEquals(listOf<Any?>("a", 1.0), (dataFrame.getValueAt(0, "tags") as Array<*>).toList())
        assertEquals(mapOf("x" to 1.0), dataFrame.getValueAt(1, "extra"))
    }

    @Test
    fun dataMember() {
        val dataFrame = JsonElementDataFrame.parse("""{"data": [{"a": 1}, {"a": 2}]}""")
        assertEquals(2, dataFrame.rowCount)
        assertEquals(2.0, dataFrame.getValueAt(1, "a"))
    }

    @Test
    fun emptyArray() {
        val dataFrame = JsonElementDataFrame.parse("[]")
        assertEquals(0, dataFrame.rowCount)
        assertEquals(0, dataFrame.columnCount)
    }

    @Test
    fun invalidRoot() {
        assertFailsWith<IllegalArgumentException> { JsonElementDataFrame.parse("""{"rows": []}""") }
    }
}
