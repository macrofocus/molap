/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.dataframe.Keep
import org.molap.dataframe.bottomK
import org.molap.dataframe.column
import org.molap.dataframe.distinct
import org.molap.dataframe.drop
import org.molap.dataframe.filter
import org.molap.dataframe.filterBy
import org.molap.dataframe.filterDouble
import org.molap.dataframe.first
import org.molap.dataframe.head
import org.molap.dataframe.isDuplicated
import org.molap.dataframe.isUnique
import org.molap.dataframe.remove
import org.molap.dataframe.rename
import org.molap.dataframe.sample
import org.molap.dataframe.select
import org.molap.dataframe.tail
import org.molap.dataframe.topK
import org.molap.dataframe.xs
import kotlin.test.Test
import kotlin.test.assertEquals

class SelectingFiltering {
    private val sales = Data.sales()

    @Test
    fun columns() {
        // tag::select-columns[]
        val slim = sales.select("city", "units")
        val noDate = sales.remove("date")
        val numbers = sales.select { numeric() }                 // units, price
        val renamed = sales.rename("units" to "quantity")
        // end::select-columns[]
        assertEquals(listOf("city", "units"), slim.columns().toList())
        assertEquals(5, noDate.columnCount)
        assertEquals(listOf("units", "price"), numbers.columns().toList())
        assertEquals("quantity", renamed.columns().toList()[4])
    }

    @Test
    fun rows() {
        // tag::rows[]
        val firstThree = sales.head(3)
        val lastTwo = sales.tail(2)
        val skipTen = sales.drop(10)
        val some = sales.sample(5, seed = 42)
        val one = sales.first()                                  // a DataRow
        println(one["city"])                                     // Zurich
        // end::rows[]
        assertEquals(3, firstThree.rowCount)
        assertEquals(listOf(10, 11), lastTwo.rows().toList())
        assertEquals(2, skipTen.rowCount)
        assertEquals(5, some.rowCount)
        assertEquals("Zurich", one["city"])
    }

    @Test
    fun filterRows() {
        // tag::filter[]
        val zurich = sales.filter { it["city"] == "Zurich" }
        val bigOrders = sales.filter { it.int("units") >= 5 && it["product"] != "Laptop" }
        // end::filter[]
        assertEquals(3, zurich.rowCount)
        assertEquals(listOf(1, 2, 5, 7, 8), bigOrders.rows().toList())
    }

    @Test
    fun filterTyped() {
        // tag::filter-typed[]
        val units by column<Int>()
        val product by column<String>()

        val bigPhones = sales.filter { it[product] == "Phone" && it[units] > 5 }
        // end::filter-typed[]
        assertEquals(listOf(1, 2, 8), bigPhones.rows().toList())
    }

    @Test
    fun filterColumn() {
        // tag::filter-column[]
        // a predicate of one column, read as an array of numbers: several times faster than a row lambda
        val cheap = sales.filterDouble("price") { it < 1000.0 }
        val west = sales.filterBy("region") { it == "West" }
        // end::filter-column[]
        assertEquals(8, cheap.rowCount)
        assertEquals(4, west.rowCount)
    }

    @Test
    fun keys() {
        // tag::xs[]
        // the rows of the values given, as pandas' xs
        val zurichPhones = sales.xs("city" to "Zurich", "product" to "Phone")
        // the rows of distinct values
        val products = sales.distinct("product")
        // end::xs[]
        assertEquals(listOf(2), zurichPhones.rows().toList())
        assertEquals(listOf("Laptop", "Phone", "Tablet"), products.valuesOf("product"))
    }

    @Test
    fun rowKeysKept() {
        // tag::keys-kept[]
        val zurich = sales.filter { it["city"] == "Zurich" }
        println(zurich.rows().toList())                // [0, 2, 5]: the keys of the rows of the source
        println(zurich.getValueAt(5, "product"))       // Tablet
        // end::keys-kept[]
        assertEquals(listOf(0, 2, 5), zurich.rows().toList())
        assertEquals("Tablet", zurich.getValueAt(5, "product"))
    }

    @Test
    fun duplicates() {
        // tag::duplicates[]
        val flagged = sales
            .isDuplicated("city", into = "repeat city")       // true where the city has other rows
            .isUnique("city", "product", into = "only one")   // true where no other row has both values
        val lastOfEach = sales.distinct("city", keep = Keep.LAST)   // the last row of each city, in row order
        val singles = sales.distinct("city", keep = Keep.NONE)      // the cities with one row: Lucerne
        // end::duplicates[]
        assertEquals(listOf<Any?>(true, true, true), flagged.valuesOf("repeat city").take(3))
        assertEquals(false, flagged.getValueAt(9, "repeat city"))
        assertEquals(List<Any?>(12) { true }, flagged.valuesOf("only one"))
        assertEquals(listOf<Any?>("Zurich", "Bern", "Geneva", "Lucerne", "Lausanne", "Basel"), lastOfEach.valuesOf("city"))
        assertEquals(listOf<Any?>("Lucerne"), singles.valuesOf("city"))
    }

    @Test
    fun topAndBottom() {
        // tag::top-k[]
        val largest = sales.topK(3, by = "units")        // the 3 largest orders, largest first
        val smallest = sales.bottomK(2, by = "units")    // the 2 smallest, smallest first
        // end::top-k[]
        assertEquals(listOf<Any?>(10, 8, 7), largest.valuesOf("units"))
        assertEquals(listOf<Any?>(1, 2), smallest.valuesOf("units"))
    }
}
