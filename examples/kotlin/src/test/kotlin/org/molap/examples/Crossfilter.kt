/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.subset.DefaultReducer
import org.molap.subset.SubsetDataFrame
import kotlin.test.Test
import kotlin.test.assertEquals

class Crossfilter {
    private val sales = Data.sales()

    @Test
    fun dimensions() {
        // tag::dimensions[]
        // a view of the rows that pass the filters of all its dimensions
        val subset = SubsetDataFrame(sales)
        val region = subset.getCategoricalDimension("region")
        val product = subset.getCategoricalDimension("product")
        val units = subset.getOrdinalDimension("units")

        region.filterExact("West")
        println(subset.rows().toList())             // [1, 4, 7, 10]

        units.filterRange(5, 100)
        println(subset.rows().toList())             // [1, 7]: West, and 5 units or more

        region.filterAll()                          // the filter of the region cleared
        println(subset.rows().toList())             // [1, 2, 5, 7, 8]
        // end::dimensions[]
        assertEquals(listOf(1, 2, 5, 7, 8), subset.rows().toList())
        assertEquals(listOf("Phone", "Phone", "Tablet", "Tablet", "Phone"), subset.valuesOf("product"))
        product.filterAll()
    }

    @Test
    fun groups() {
        // tag::groups[]
        val subset = SubsetDataFrame(sales)
        val region = subset.getCategoricalDimension("region")
        val product = subset.getCategoricalDimension("product")
        val orders = product.getGroup(DefaultReducer())   // the rows of each product, kept up to date

        region.filterExact("West")

        // the filters of the other dimensions apply, not the dimension's own (as in crossfilter.js):
        // each chart shows what the others select
        println(product.bins?.map { it to orders.getValue(it) })    // [(Laptop, 1.0), (Phone, 2.0), (Tablet, 1.0)]
        println(region.activeBins?.toList())                        // every region still
        // end::groups[]
        assertEquals(listOf("Laptop" to 1.0, "Phone" to 2.0, "Tablet" to 1.0), product.bins?.map { it to orders.getValue(it) })
        assertEquals(4, region.activeBins?.toList()?.size)
    }
}
