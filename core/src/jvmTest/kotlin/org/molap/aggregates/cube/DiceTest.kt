/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cube

import org.molap.dataframe.IntColumn
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import java.util.TreeSet
import kotlin.test.Test
import kotlin.test.assertEquals

class DiceTest {
    /** The sets of Java that throw when asked about null leave out the rows without a value, as any set without null. */
    @Test
    fun ofASetThatRefusesNull() {
        val df = columnStoreOf(
            "shop" to dataColumnOf(String::class, listOf("a", null, "b", "b")),
            "units" to IntColumn(intArrayOf(1, 2, 3, 4)),
        )
        val shops = df.aggregate(df.getSum("units")!!).drillDown("shop")
        for (some in listOf<Set<Any?>>(java.util.Set.of("a"), TreeSet(listOf("a")), setOf("a"))) {
            val diced = shops.dice(some)
            assertEquals(listOf<List<Any?>>(listOf("a", 1.0)), diced.rows().map { listOf(diced.getValueAt(it, "shop"), diced.getValueAt(it, "Sum(units)")) })
        }
    }
}
