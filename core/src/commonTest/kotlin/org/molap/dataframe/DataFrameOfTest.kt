/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DataFrameOfTest {
    private fun cells(frame: DataFrame<Int, String, *>) =
        frame.rows().map { row -> frame.columns().map { column -> frame.getValueAt(row, column) } }

    /** Names given in a list make the same frame as names given one by one. */
    @Test
    fun namesInAList() {
        val frame = dataFrameOf(listOf("name", "age"))("Ann", 30, "Ben", null)
        val same = dataFrameOf("name", "age")("Ann", 30, "Ben", null)
        assertEquals(listOf("name", "age"), frame.columns().toList())
        assertEquals(listOf(listOf<Any?>("Ann", 30), listOf("Ben", null)), cells(frame))
        assertEquals(cells(same), cells(frame))
        assertEquals(listOf(String::class, Int::class), frame.columns().map { frame.getColumnClass(it) })
    }

    /** Any collection of names, each value a cell, a list too. */
    @Test
    fun namesInASetAndAListAsACell() {
        val frame = dataFrameOf(linkedSetOf("a", "b"))(listOf(1, 2), "x")
        assertEquals(listOf(listOf<Any?>(listOf(1, 2), "x")), cells(frame))
    }

    @Test
    fun theNumberOfValuesMustFit() {
        assertFailsWith<IllegalArgumentException> { dataFrameOf(listOf("a", "b"))(1, 2, 3) }
        assertFailsWith<IllegalArgumentException> { dataFrameOf(emptyList())(1) }
        assertEquals(0, dataFrameOf(listOf("a", "b"))().rowCount)
    }
}
