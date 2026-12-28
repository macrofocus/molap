/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.test.Test
import kotlin.test.assertEquals

class MapDataFrameTest {
    @Test
    fun dslTo() {
        val people = mapOf(
            "alice" to Person("Alice", 30, "Paris"),
            "bob" to Person("Bob", 15, "London"),
            "charlie" to Person("Charlie", 22, "New York")
        )
        val dataFrame = people.toDataFrame {
            "name" to { name }
            "age" to { age }
            "isAdult" to { isAdult() }
            "comment" to { comment }
        }
        assertEquals(String::class, dataFrame.getColumnClass("name"))
        assertEquals(Int::class, dataFrame.getColumnClass("age"))
        assertEquals(Boolean::class, dataFrame.getColumnClass("isAdult"))
        assertEquals(String::class, dataFrame.getColumnClass("comment"))

        assertEquals(0, dataFrame.columnIndex.getAddress("name"))
        assertEquals(1, dataFrame.columnIndex.getAddress("age"))
        assertEquals(2, dataFrame.columnIndex.getAddress("isAdult"))
        assertEquals(3, dataFrame.columnIndex.getAddress("comment"))

        assertEquals(0, dataFrame.rowIndex.getAddress("alice"))
        assertEquals(1, dataFrame.rowIndex.getAddress("bob"))
        assertEquals(2, dataFrame.rowIndex.getAddress("charlie"))
    }
}
