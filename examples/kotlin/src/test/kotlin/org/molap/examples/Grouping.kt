/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.dataframe.RankMethod
import org.molap.dataframe.count
import org.molap.dataframe.groupBy
import org.molap.dataframe.over
import org.molap.dataframe.topK
import org.molap.dataframe.sortBy
import org.molap.dataframe.sumOf
import kotlin.test.Test
import kotlin.test.assertEquals

class Grouping {
    private val sales = Data.sales()

    @Test
    fun simple() {
        // tag::group-sum[]
        val unitsByRegion = sales.groupBy("region").sum("units")
        // region  | units
        // East    | 15
        // West    | 22
        // Central | 8
        // North   | 10
        // end::group-sum[]
        assertEquals(listOf("East", "West", "Central", "North"), unitsByRegion.valuesOf("region"))
        assertEquals(listOf(15L, 22L, 8L, 10L), unitsByRegion.valuesOf("units"))
    }

    @Test
    fun aggregate() {
        // tag::group-aggregate[]
        val summary = sales.groupBy("product").aggregate {
            sum("units")
            mean("price", into = "average price")
            count("orders")
            countDistinct("city", into = "cities")
            percentile("units", 50.0, into = "median units")   // 0 to 100
        }
        // end::group-aggregate[]
        assertEquals(listOf("product", "units", "average price", "orders", "cities", "median units"), summary.columns().toList())
        assertEquals(listOf("Laptop", "Phone", "Tablet"), summary.valuesOf("product"))
        assertEquals(listOf(4, 5, 3), summary.valuesOf("orders"))
        assertEquals(summary.valuesOf("median units"), sales.groupBy("product").aggregate { median("units", into = "median units") }.valuesOf("median units"))
    }

    @Test
    fun severalKeys() {
        // tag::group-keys[]
        val byRegionAndProduct = sales.groupBy("region", "product").sum("units")
        val orders = sales.groupBy("city").count()                  // a column "count"
        val largestFirst = sales.groupBy("city").sortByCount().count()
        // end::group-keys[]
        assertEquals(listOf("region", "product", "units"), byRegionAndProduct.columns().toList())
        assertEquals(11, byRegionAndProduct.rowCount)
        assertEquals(listOf(3, 2, 2, 2, 2, 1), orders.sortBy { "count".desc() }.valuesOf("count"))
        assertEquals("Zurich", largestFirst.valuesOf("city").first())
    }

    @Test
    fun groupsAsFrames() {
        // tag::groups[]
        val byCity = sales.groupBy("city")

        // the first row of each group, the row of the largest order of each
        val first = byCity.first()
        val largest = byCity.maxBy("units")

        // each group as a frame of its own
        byCity.forEach { key, group -> println("${key["city"]}: ${group.rowCount} orders") }
        // end::groups[]
        assertEquals(listOf(0, 1, 3, 4, 8, 9), first.rows().toList())
        assertEquals(listOf(7, 10, 4, 4, 8, 3), largest.valuesOf("units"))
    }

    @Test
    fun custom() {
        // tag::group-custom[]
        val revenue = sales.groupBy("region").aggregate {
            custom("revenue", Double::class) { group ->
                group.sumOf { it.int("units") * it.double("price") }
            }
        }
        // end::group-custom[]
        assertEquals(listOf(10_550.0, 14_380.0, 5_070.0, 7_600.0), revenue.valuesOf("revenue"))
    }

    @Test
    fun windows() {
        // tag::over[]
        // an aggregate per group, on every row of the group (Polars' over, SQL's window functions)
        val withTotals = sales
            .over("city").sum("units", into = "city units")
            .over("product").mean("price", into = "product price")
            .over("city").rank("units", into = "rank in city", method = RankMethod.DENSE, descending = true)
        // city   | product | units | city units | product price | rank in city
        // Zurich | Laptop  | 3     | 15         | 1200.0        | 3
        // Geneva | Phone   | 10    | 16         | 650.0         | 1
        // Zurich | Phone   | 7     | 15         | 650.0         | 1
        // end::over[]
        assertEquals(listOf(15, 16, 15), withTotals.valuesOf("city units").take(3).map { (it as Number).toInt() })
        assertEquals(listOf(1200.0, 650.0, 650.0), withTotals.valuesOf("product price").take(3).map { (it as Number).toDouble() })
        assertEquals(listOf(3, 1, 1), withTotals.valuesOf("rank in city").take(3).map { (it as Number).toInt() })
        assertEquals(sales.rowCount, withTotals.rowCount)
    }

    @Test
    fun topPerGroup() {
        // tag::group-top-k[]
        val largestPerRegion = sales.groupBy("region").topK(1, by = "units")   // the largest order of each region
        // end::group-top-k[]
        assertEquals(setOf(7, 10, 4, 8), largestPerRegion.valuesOf("units").map { (it as Number).toInt() }.toSet())
        assertEquals(4, largestPerRegion.rowCount)
    }
}
