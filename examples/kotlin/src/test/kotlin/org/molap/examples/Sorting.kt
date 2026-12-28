/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.dataframe.reverse
import org.molap.dataframe.shuffle
import org.molap.dataframe.sortBy
import org.molap.dataframe.sortByDescending
import org.molap.dataframe.sortWith
import org.molap.dataframe.take
import kotlin.test.Test
import kotlin.test.assertEquals

class Sorting {
    private val sales = Data.sales()

    @Test
    fun byColumns() {
        // tag::sort-by[]
        val byCity = sales.sortBy("city")
        val byCityThenUnits = sales.sortBy("city", "units")
        val topSellers = sales.sortByDescending("units").take(3)
        // end::sort-by[]
        assertEquals("Basel", byCity.getValueAt(byCity.getRowKey(0), "city"))
        assertEquals(listOf(10, 8, 7), topSellers.valuesOf("units"))
        assertEquals(listOf(2, 8), byCityThenUnits.valuesOf("units").take(2))
    }

    @Test
    fun dsl() {
        // tag::sort-dsl[]
        val sorted = sales.sortBy { "region".asc() and "units".desc() }
        val nullsFirst = sales.sortBy { "price".desc().nullsFirst() }
        // end::sort-dsl[]
        assertEquals(listOf("Central", "Central", "Central", "East"), sorted.valuesOf("region").take(4))
        assertEquals(listOf(4, 3, 1), sorted.valuesOf("units").take(3))
        assertEquals(1200.0, nullsFirst.valuesOf("price").first())
    }

    @Test
    fun comparator() {
        // tag::sort-with[]
        val byCityLength = sales.sortWith(compareBy { (it["city"] as String).length })
        val reversed = sales.reverse()
        val shuffled = sales.shuffle(seed = 7)
        // end::sort-with[]
        assertEquals("Bern", byCityLength.valuesOf("city").first())
        assertEquals(11, reversed.rows().first())
        assertEquals(12, shuffled.rowCount)
    }
}
