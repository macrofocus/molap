/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import kotlin.jvm.JvmClassMappingKt.getKotlinClass
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.molap.api.Frame
import org.molap.dataframe.{ColumnSliceKt, ExpressionsKt, OperationsKt}

class ComputedColumns:
  private val sales = Data.sales()

  @Test def lambda(): Unit =
    // tag::add-lambda[]
    // the class of the new column is a KClass (the reified Kotlin overload is not callable from Scala);
    // int(column, valueIfNull) and double(column) read the cells unboxed
    val withRevenue = OperationsKt.add(sales, "revenue", getKotlinClass(classOf[java.lang.Double]),
      row => row.int("units", 0) * row.double("price"))
    println(withRevenue.getValueAt(0, "revenue")) // 3600.0
    // end::add-lambda[]
    assertEquals(3600.0, withRevenue.getValueAt(0, "revenue"))
    assertEquals(37_600.0, ColumnSliceKt.sum(withRevenue, "revenue"))

  @Test def expression(): Unit =
    // tag::add-expression[]
    // a column computed by an expression: a view, computed when first read
    val withRevenue = ExpressionsKt.add(sales, "revenue", "units * price")
    println(ColumnSliceKt.sum(withRevenue, "revenue")) // 37600.0
    // end::add-expression[]
    assertEquals(37_600.0, ColumnSliceKt.sum(withRevenue, "revenue"))

  @Test def frameWithColumn(): Unit =
    // tag::with-column[]
    val sales = Frame.Companion.readCsv(Data.salesCsv, ',')
    val df = sales
      .withColumn("revenue", "units * price")
      .withColumn("price", "price * 1.081") // replaces the column of that name
    // end::with-column[]
    assertEquals(List("date", "region", "city", "product", "units", "price", "revenue"), df.columnNames().toList)
    assertEquals(3600.0, df.value(0, "revenue"))
    assertEquals(1200.0 * 1.081, df.doubles("price")(0), 1e-9)
