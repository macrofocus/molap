/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ReflectionTest {
    data class Person(val name: String, val age: Int, val score: Double?, val city: String = "Zurich")

    @Test
    fun objectsToColumnsAndBack() {
        val people = listOf(Person("a", 30, 1.5), Person("b", 40, null, "Bern"))
        val df = people.toColumnStore()
        assertEquals(listOf("name", "age", "score", "city"), df.columns().toList())
        assertEquals(IntColumn::class, df.dataColumn("age")::class)
        assertEquals(people, df.toListOf<Person>())
        // numbers converted, a missing column with a default taking it
        val other = dataFrameOf("name", "age", "score")("c", 5L, 2)
        assertEquals(listOf(Person("c", 5, 2.0)), other.toListOf<Person>())
        assertFailsWith<IllegalArgumentException> { dataFrameOf("name")("x").toListOf<Person>() }
    }
}
