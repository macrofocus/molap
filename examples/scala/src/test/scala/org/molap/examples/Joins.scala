/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import kotlin.Pair
import kotlin.jvm.JvmClassMappingKt.getKotlinClass
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.molap.api.Frame
import org.molap.dataframe.{ColumnStoreDataFrameKt, DataColumnKt, OperationsKt}

import scala.jdk.CollectionConverters.*

class Joins:
  private val sales = Data.sales()

  // tag::cantons[]
  private val cantons = ColumnStoreDataFrameKt.columnStoreOf(
    Pair("city", DataColumnKt.dataColumnOf(getKotlinClass(classOf[String]),
      List("Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Winterthur").asJava)),
    Pair("canton", DataColumnKt.dataColumnOf(getKotlinClass(classOf[String]),
      List("ZH", "GE", "BE", "VD", "BS", "ZH").asJava)),
  )
  // end::cantons[]

  @Test def innerAndLeft(): Unit =
    // tag::inner-left[]
    // the keys are an array, followed by the suffixes of the columns both frames have (as pandas)
    val inner = OperationsKt.innerJoin(sales, cantons, Array("city"), Pair("", "_right")) // Lucerne left out
    val left = OperationsKt.leftJoin(sales, cantons, Array("city"), Pair("", "_right"))   // its canton null
    val full = OperationsKt.fullJoin(sales, cantons, Array("city"), Pair("", "_right"))   // and Winterthur
    // end::inner-left[]
    assertEquals(11, inner.getRowCount)
    assertEquals(12, left.getRowCount)
    assertEquals(13, full.getRowCount)
    assertNull(left.getValueAt(9, "canton"))

  @Test def semiAnti(): Unit =
    // tag::semi-anti[]
    val inCantons = OperationsKt.filterJoin(sales, cantons, "city")  // the sales of a city in the cantons
    val elsewhere = OperationsKt.excludeJoin(sales, cantons, "city") // the others
    // end::semi-anti[]
    assertEquals(11, inCantons.getRowCount)
    assertEquals(List("Lucerne"), elsewhere.valuesOf("city"))

  @Test def collisions(): Unit =
    val targets = ColumnStoreDataFrameKt.columnStoreOf(
      Pair("city", DataColumnKt.dataColumnOf(getKotlinClass(classOf[String]), List("Zurich", "Geneva").asJava)),
      Pair("units", DataColumnKt.intColumnOf(20, 15)),
    )
    // tag::collisions[]
    // a column in both frames (other than the key) renamed by a Scala function
    val vsTarget = OperationsKt.innerJoin(sales, targets, Array("city"), (name: String) => s"target $name")
    // end::collisions[]
    assertEquals(List("date", "region", "city", "product", "units", "price", "target units"), vsTarget.columns().asScala.toList)

  @Test def frameJoin(): Unit =
    // tag::frame-join[]
    // org.molap.api.Frame: how is inner, left, right, full, semi or anti
    val sales = Frame.Companion.readCsv(Data.salesCsv, ',')
    val cantons = Frame.Companion.readCsv("city,canton\nZurich,ZH\nGeneva,GE\nBern,BE\nLausanne,VD\nBasel,BS", ',')
    val left = sales.join(cantons, Array("city"), "left", "_right")
    val withoutCanton = sales.join(cantons, Array("city"), "anti", "_right")
    // end::frame-join[]
    assertEquals(12, left.getRowCount)
    assertEquals(List("Lucerne"), withoutCanton.values("city").toList)
