/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.test.Test
import kotlin.test.assertEquals

class ListDataFrameTest {
    @Test
    fun dsl() {
        val people = listOf(
            Person("Alice", 30, "Paris"),
            Person("Bob", 15, "London"),
            Person("Charlie", 22, "New York")
        )
        val dataFrame = people.toDataFrame {
            column("name") { it.name }
            column("age") { it.age }
            column("isAdult") { it.isAdult() }
            column("comment") { it.comment }
        }
//        val dataFrame = people.toDataFrame(
//            Pair("name", createColumn<Person, String> { it.name }),
//            Pair("age", createColumn<Person, Int> { it.age }),
//            Pair("isAdult", createColumn<Person, Boolean> { it.isAdult() })
//        )
        assertEquals(String::class, dataFrame.getColumnClass("name"))
        assertEquals(Int::class, dataFrame.getColumnClass("age"))
        assertEquals(Boolean::class, dataFrame.getColumnClass("isAdult"))
        assertEquals(String::class, dataFrame.getColumnClass("comment"))
    }

    @Test
    fun dslTo() {
        val people = listOf(
            Person("Alice", 30, "Paris"),
            Person("Bob", 15, "London"),
            Person("Charlie", 22, "New York")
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

        assertEquals(0, dataFrame.rowIndex.getAddress(people[0]))
        assertEquals(1, dataFrame.rowIndex.getAddress(people[1]))
        assertEquals(2, dataFrame.rowIndex.getAddress(people[2]))
    }
}
