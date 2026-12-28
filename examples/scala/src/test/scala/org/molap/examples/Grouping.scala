/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import kotlin.Unit as KUnit
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.molap.api.Frame
import org.molap.dataframe.GroupByKt

import scala.jdk.CollectionConverters.*

class Grouping:
  private val sales = Data.sales()

  @Test def simple(): Unit =
    // tag::group-sum[]
    // a row per region, in the order the regions first appear; the sum of an Int column is a Long
    val unitsByRegion = GroupByKt.groupBy(sales, "region").sum("units")
    // end::group-sum[]
    assertEquals(List("East", "West", "Central", "North"), unitsByRegion.valuesOf("region"))
    assertEquals(List(15L, 22L, 8L, 10L), unitsByRegion.valuesOf("units"))

  @Test def aggregate(): Unit =
    // tag::group-aggregate[]
    // the Kotlin block GroupAggregations.() -> Unit is a Scala function of the aggregations that returns
    // kotlin.Unit.INSTANCE; every aggregation names its source column and the column of its result
    val summary = GroupByKt.groupBy(sales, "product").aggregate { a =>
      a.sum("units", "units")
      a.mean("price", "average price")
      a.count("orders")
      a.countDistinct("city", "cities")
      a.percentile("units", 50.0, "median units") // from 0 to 100
      KUnit.INSTANCE
    }
    // end::group-aggregate[]
    assertEquals(List("product", "units", "average price", "orders", "cities", "median units"), summary.columns().asScala.toList)
    assertEquals(List("Laptop", "Phone", "Tablet"), summary.valuesOf("product"))
    assertEquals(List(4, 5, 3), summary.valuesOf("orders"))
    assertEquals(List(2.0, 7.0, 5.0), summary.valuesOf("median units"))

  @Test def severalKeys(): Unit =
    // tag::group-keys[]
    val byRegionAndProduct = GroupByKt.groupBy(sales, "region", "product").sum("units")
    val orders = GroupByKt.groupBy(sales, "city").count("orders")
    // end::group-keys[]
    assertEquals(List("region", "product", "units"), byRegionAndProduct.columns().asScala.toList)
    assertEquals(11, byRegionAndProduct.getRowCount)
    assertEquals(List(3, 2, 2, 2, 2, 1), orders.valuesOf("orders").map(_.asInstanceOf[Int]).sorted.reverse)

  @Test def frameAgg(): Unit =
    // tag::frame-agg[]
    // org.molap.api.Frame: each aggregation as text, "function(column) as name"
    val sales = Frame.Companion.readCsv(Data.salesCsv, ',')
    val summary = sales.groupBy("product").agg(
      "sum(units) as units",
      "mean(price) as average price",
      "count() as orders",
      "n_unique(city) as cities",
      "median(units) as median units",
    )
    // end::frame-agg[]
    assertEquals(List("product", "units", "average price", "orders", "cities", "median units"), summary.columnNames().toList)
    assertEquals(List(4, 5, 3), summary.values("orders").toList)
