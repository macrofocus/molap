/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.molap.api.Frame
import org.molap.dataframe.{ColumnSliceKt, DescribeKt}

import scala.jdk.CollectionConverters.*

class Statistics:
  private val sales = Data.sales()

  @Test def columns(): Unit =
    // tag::column-statistics[]
    println(ColumnSliceKt.sum(sales, "units"))             // 55.0
    println(ColumnSliceKt.mean(sales, "units"))            // 4.583…
    println(ColumnSliceKt.median(sales, "units"))          // 4.0
    println(ColumnSliceKt.min(sales, "price"))             // 480.0
    println(ColumnSliceKt.max(sales, "price"))             // 1200.0
    println(ColumnSliceKt.std(sales, "units", 1))          // the sample standard deviation
    println(DescribeKt.percentile(sales, "units", 90.0))   // 7.9
    // end::column-statistics[]
    assertEquals(55.0, ColumnSliceKt.sum(sales, "units"))
    assertEquals(4.0, ColumnSliceKt.median(sales, "units"))
    assertEquals(480.0, ColumnSliceKt.min(sales, "price"))

  @Test def describeAll(): Unit =
    // tag::describe[]
    val summary = DescribeKt.describe(sales)
    // a row per column: name, type, count, unique, nulls, top, freq, mean, std, min, p25, median, p75, max
    // end::describe[]
    assertEquals(6, summary.getRowCount)
    assertEquals("name", summary.columns().asScala.head)

  @Test def counts(): Unit =
    // tag::value-counts[]
    val products = DescribeKt.valueCounts(sales, "product", true)
    // product | count
    // Phone   | 5
    // Laptop  | 4
    // Tablet  | 3
    // end::value-counts[]
    assertEquals(List("Phone", "Laptop", "Tablet"), products.valuesOf("product"))

  @Test def correlation(): Unit =
    // tag::corr[]
    val matrix = DescribeKt.corr(sales, "units", "price")
    // end::corr[]
    assertEquals(2, matrix.getRowCount)

  @Test def frameStatistics(): Unit =
    // tag::frame-statistics[]
    val sales = Frame.Companion.readCsv(Data.salesCsv, ',')
    val summary = sales.describe()
    val counts = sales.valueCounts("product")
    val prices: Array[Double] = sales.doubles("price") // unboxed
    // end::frame-statistics[]
    assertEquals(List("Phone", "Laptop", "Tablet"), counts.values("product").toList)
    assertEquals(12, prices.length)
    assertTrue(summary.getRowCount >= 2)
