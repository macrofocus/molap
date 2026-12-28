/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import kotlin.Pair
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.molap.api.Frame
import org.molap.dataframe.OperationsKt

import scala.jdk.CollectionConverters.*

class SelectingFiltering:
  private val sales = Data.sales()

  @Test def columns(): Unit =
    // tag::select-columns[]
    val slim = OperationsKt.select(sales, "city", "units")
    val noDate = OperationsKt.remove(sales, "date")
    val renamed = OperationsKt.rename(sales, Pair("units", "quantity"))
    // end::select-columns[]
    assertEquals(List("city", "units"), slim.columns().asScala.toList)
    assertEquals(5, noDate.getColumnCount)
    assertEquals("quantity", renamed.columns().asScala.toList(4))

  @Test def rows(): Unit =
    // tag::rows[]
    val firstThree = OperationsKt.take(sales, 3)
    val lastTwo = OperationsKt.takeLast(sales, 2)
    val skipTen = OperationsKt.drop(sales, 10)
    // end::rows[]
    assertEquals(3, firstThree.getRowCount)
    assertEquals(List(10, 11), lastTwo.rows().asScala.toList)
    assertEquals(2, skipTen.getRowCount)

  @Test def filterRows(): Unit =
    // tag::filter[]
    // a Scala function is a Kotlin (DataRow) -> Boolean: the row reads its cells by column
    val zurich = OperationsKt.filter(sales, row => row.get("city") == "Zurich")
    val bigOrders = OperationsKt.filter(sales, row => row.int("units", 0) >= 5 && row.get("product") != "Laptop")
    // end::filter[]
    assertEquals(3, zurich.getRowCount)
    assertEquals(List(1, 2, 5, 7, 8), bigOrders.rows().asScala.toList)

  @Test def filterColumn(): Unit =
    // tag::filter-column[]
    // a predicate of one column, read as an array of numbers: several times faster than a row function
    val cheap = OperationsKt.filterDouble(sales, "price", price => price < 1000.0)
    val west = OperationsKt.filterBy(sales, "region", region => region == "West")
    // end::filter-column[]
    assertEquals(8, cheap.getRowCount)
    assertEquals(4, west.getRowCount)

  @Test def keysKept(): Unit =
    // tag::keys-kept[]
    val zurich = OperationsKt.filter(sales, row => row.get("city") == "Zurich")
    println(zurich.rows())                   // [0, 2, 5]: the keys of the rows of the source
    println(zurich.getValueAt(5, "product")) // Tablet
    // end::keys-kept[]
    assertEquals(List(0, 2, 5), zurich.rows().asScala.toList)
    assertEquals("Tablet", zurich.getValueAt(5, "product"))

  @Test def frameFilter(): Unit =
    // tag::frame-filter[]
    // org.molap.api.Frame: the condition in MOLAP's expression language
    val sales = Frame.Companion.readCsv(Data.salesCsv, ',')
    val bigPhones = sales.filter("product = 'Phone' AND units > 5").select("city", "units")
    val zurich = sales.filter("city = 'Zurich'").head(2)
    // end::frame-filter[]
    assertEquals(3, bigPhones.getRowCount)
    assertEquals(List("Geneva", "Zurich", "Basel"), bigPhones.values("city").toList)
    assertEquals(2, zurich.getRowCount)
