/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.test.Test
import kotlin.test.assertEquals

/** Arrays are grouped by their elements: each array was a group of its own. */
class ArrayGroupsTest {
    private fun counts(vararg values: Any?): List<Any?> {
        val frame = columnStoreOf("v" to dataColumnOf(Any::class, values.toList()), "one" to IntColumn(IntArray(values.size) { 1 }))
        val groups = frame.groupBy("v").aggregate { sum("one", "n") }
        return groups.readValues("n").map { (it as Number).toInt() }
    }

    @Test
    fun byTheirElements() {
        assertEquals(listOf<Any?>(2, 1), counts(intArrayOf(1, 2), intArrayOf(1, 2), intArrayOf(2, 1)))
        assertEquals(listOf<Any?>(2, 1, 1), counts(doubleArrayOf(0.5), doubleArrayOf(0.5), doubleArrayOf(), null))
        assertEquals(listOf<Any?>(2, 2), counts(arrayOf("a", null), byteArrayOf(1), arrayOf("a", null), byteArrayOf(1)))
        assertEquals(listOf<Any?>(2), counts(arrayOf<Any?>(intArrayOf(1), "a"), arrayOf<Any?>(intArrayOf(1), "a")))
        // Not a list of the same elements
        assertEquals(listOf<Any?>(1, 2), counts(intArrayOf(1, 2), listOf(1, 2), listOf(1, 2)))
    }
}
