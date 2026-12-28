/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.aggregates.AggregateDataFrame
import org.molap.aggregates.cube.Group
import org.molap.csv.readCsv
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.getCount
import org.molap.dataframe.getMean
import kotlin.test.Test
import kotlin.test.assertEquals

class OlapCube {
    private val sales = Data.sales()

    /** The value of [column] in each group, by its path. */
    private fun AggregateDataFrame<String>.byPath(column: String): Map<List<Any?>, Any?> =
        rows().associate { g: Group? -> g!!.path!!.toList() to getValueAt(g, column) }

    @Test
    fun drillDown() {
        // tag::cube[]
        // the aggregations of the cube: computed for any group, cached once computed
        val cube = sales.aggregate(sales.getSum("units")!!, sales.getCount("units"))
        println(cube.columns().toList())              // [Sum(units), Count(units)]: the apex, one row for all

        val byRegion = cube.drillDown("region")       // [region, Sum(units), Count(units)]
        for (group in byRegion.rows()) {
            println("${group!!.last}: ${byRegion.getValueAt(group, "Sum(units)")}")     // East: 15.0 …
        }

        val byCity = byRegion.drillDown("city")       // [region, city, Sum(units), Count(units)]
        val path = byCity.rows().first()!!.path       // [East, Zurich], [Central, Bern] …
        val back = byCity.drillUp()                   // by region again, from the cache
        // end::cube[]
        assertEquals(listOf("Sum(units)", "Count(units)"), cube.columns().toList())
        assertEquals(1, cube.rowCount)
        assertEquals(2, path!!.size)
        assertEquals<Map<List<Any?>, Any?>>(mapOf(listOf("East") to 15.0, listOf("West") to 22.0, listOf("Central") to 8.0, listOf("North") to 10.0), byRegion.byPath("Sum(units)"))
        assertEquals<Any?>(16.0, byCity.byPath("Sum(units)")[listOf<Any?>("West", "Geneva")])
        assertEquals(4, back.rowCount)
    }

    @Test
    fun readGroups() {
        // tag::cube-read[]
        // the row keys of a level are its groups: path is nullable in its type only, and holds a value per level
        val cities = sales.aggregate(sales.getSum("units")!!.`as`("units")).drillDown("region", "city")
        for (group in cities.rows()) {
            val (region, city) = group!!.path!!
            println("$region, $city: ${cities.getValueAt(group, "units")}")     // East, Zurich: 15.0 …
        }
        // end::cube-read[]
        assertEquals(15.0, (cities.byPath("units")[listOf("East", "Zurich")] as Number).toDouble())
        assertEquals(6, cities.rowCount)
    }

    @Test
    fun sliceDice() {
        // tag::slice-dice[]
        val byRegion = sales.aggregate(sales.getSum("units")!!).drillDown("region")

        val west = byRegion.slice("West")                         // one member
        val eastAndNorth = byRegion.dice(setOf("East", "North"))  // a set of members
        val ordered = byRegion.order(sales.getSum("units"))       // the groups by their sum
        // end::slice-dice[]
        assertEquals(listOf(listOf("West")), west.rows().map { it!!.path!!.toList() })
        assertEquals(setOf(listOf("East"), listOf("North")), eastAndNorth.rows().map { it!!.path!!.toList() }.toSet())
        assertEquals(listOf("Central", "North", "East", "West"), ordered.rows().map { it!!.last })
    }

    @Test
    fun pivot() {
        // tag::cube-pivot[]
        val table = sales.aggregate(sales.getSum("units")!!)
            .drillDown("region", "product")
            .pivot(sales.getSum("units"))      // the products as columns
        // [region, Laptop, Phone, Tablet]
        // end::cube-pivot[]
        assertEquals(listOf("region", "Laptop", "Phone", "Tablet"), table.columns().toList())
        assertEquals(4, table.rowCount)
    }

    @Test
    fun named() {
        // tag::cube-named[]
        val cube = sales.aggregate(
            sales.getSum("units")!!.`as`("units"),
            sales.getMean("price").`as`("average price"),
        ).drillDown("product")
        // [product, units, average price]
        // end::cube-named[]
        assertEquals(listOf("product", "units", "average price"), cube.columns().toList())
    }

    @Test
    fun live() {
        // tag::cube-live[]
        val table = MutableColumnStoreDataFrame(ColumnStoreDataFrame.readCsv(Data.salesCsv))
        val byRegion = table.aggregate(table.getSum("units")!!).drillDown("region")

        table.setValueAt(0, "units", 13)          // East: 25 units rather than 15, the cache cleared
        // end::cube-live[]
        assertEquals<Any?>(25.0, byRegion.byPath("Sum(units)")[listOf<Any?>("East")])
    }
}
