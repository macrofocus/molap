/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.test.Test
import kotlin.test.assertEquals

/** The least and greatest values of a column of no one type leave a NaN out, wherever it is. */
class MixedColumnExtremesTest {
    @Test
    fun withoutNaN() {
        for (values in listOf(listOf(1, Double.NaN, 5, 3.5), listOf(Double.NaN, 5, 1, null), listOf(5.0, 1.0, Double.NaN))) {
            val df = columnStoreOf("g" to dataColumnOf(String::class, values.map { "a" }), "m" to dataColumnOf(Any::class, values))
            assertEquals(5.0, (df.maxByOrNull("m")!!["m"] as Number).toDouble(), "$values")
            assertEquals(1.0, (df.minByOrNull("m")!!["m"] as Number).toDouble(), "$values")
            for ((expected, result) in listOf(5.0 to df.groupBy("g").max("m"), 1.0 to df.groupBy("g").min("m"))) {
                assertEquals(expected, (result.getValueAt(result.getRowKey(0), result.columns().last()) as Number).toDouble(), "$values")
            }
        }
        val mixed = columnStoreOf("m" to dataColumnOf(Any::class, listOf(7, "b", Double.NaN, "a", 10)))
        assertEquals("b", mixed.maxByOrNull("m")!!["m"])
        assertEquals(7, mixed.minByOrNull("m")!!["m"])
    }
}
