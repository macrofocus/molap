/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.molap.api.Frame
import org.molap.dataframe.{ConstructionKt, GroupByKt, ReshapeKt}

import scala.jdk.CollectionConverters.*

class Reshaping:
  private val sales = Data.sales()

  @Test def pivots(): Unit =
    // tag::pivot[]
    // a row per region, a column per product, the units sold
    val wide = ReshapeKt.pivot(GroupByKt.groupBy(sales, "region"), "product").sum("units")
    // region  | Laptop | Phone | Tablet
    // East    | 3      | 7     | 5
    // West    | 2      | 14    | 6
    // Central | 1      | 3     | 4
    // North   | 2      | 8     |
    // end::pivot[]
    assertEquals(List("region", "Laptop", "Phone", "Tablet"), wide.columns().asScala.toList)
    assertNull(wide.valuesOf("Tablet")(3))

  @Test def gatherLong(): Unit =
    // tag::gather[]
    val wide = ConstructionKt.dataFrameOf("city", "2025", "2026").invoke("Zurich", 10, 12, "Bern", 4, 6)
    // the columns to gather are an array: the names of the key and value columns follow
    val long = ReshapeKt.gather(wide, Array("2025", "2026"), "year", "units", false)
    // city   | year | units
    // Zurich | 2025 | 10
    // Zurich | 2026 | 12
    // Bern   | 2025 | 4
    // Bern   | 2026 | 6
    // end::gather[]
    assertEquals(4, long.getRowCount)
    assertEquals(List(10, 12, 4, 6), long.valuesOf("units"))

  @Test def frameReshape(): Unit =
    // tag::frame-pivot-melt[]
    val sales = Frame.Companion.readCsv(Data.salesCsv, ',')
    val wide = sales.pivot(Array("region"), "product", "units", "sum")
    val long = wide.melt(Array("region"), Array("Laptop", "Phone", "Tablet"), "product", "units")
    // end::frame-pivot-melt[]
    assertEquals(List("region", "Laptop", "Phone", "Tablet"), wide.columnNames().toList)
    assertEquals(12, long.getRowCount)
