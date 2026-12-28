/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.molap.api.Frame
import org.molap.dataframe.OperationsKt

class Sorting:
  private val sales = Data.sales()

  @Test def byColumns(): Unit =
    // tag::sort-by[]
    val byCity = OperationsKt.sortBy(sales, "city")
    val byCityThenUnits = OperationsKt.sortBy(sales, "city", "units")
    val topSellers = OperationsKt.take(OperationsKt.sortByDescending(sales, "units"), 3)
    // end::sort-by[]
    assertEquals("Basel", byCity.getValueAt(byCity.getRowKey(0), "city"))
    assertEquals(List(10, 8, 7), topSellers.valuesOf("units"))
    assertEquals(List(2, 8), byCityThenUnits.valuesOf("units").take(2))

  @Test def dsl(): Unit =
    // tag::sort-dsl[]
    // the receiver of the Kotlin block is the parameter of the Scala function
    val sorted = OperationsKt.sortBy(sales, by => by.asc("region").and(by.desc("units")))
    // end::sort-dsl[]
    assertEquals(List("Central", "Central", "Central", "East"), sorted.valuesOf("region").take(4))
    assertEquals(List(4, 3, 1), sorted.valuesOf("units").take(3))

  @Test def frameSort(): Unit =
    // tag::frame-sort[]
    // one direction per column: region ascending, units descending
    val sales = Frame.Companion.readCsv(Data.salesCsv, ',')
    val sorted = sales.sort(Array("region", "units"), Array(false, true))
    // end::frame-sort[]
    assertEquals(List("Central", "Central", "Central", "East"), sorted.values("region").toList.take(4))
    assertEquals(List(4, 3, 1), sorted.values("units").toList.take(3))
