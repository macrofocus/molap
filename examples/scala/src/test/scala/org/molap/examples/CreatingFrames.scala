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
import org.molap.convert.BasicAutoConverter
import org.molap.csv.ReadCsvKt
import org.molap.dataframe.*

import scala.jdk.CollectionConverters.*

class CreatingFrames:
  @Test def fromValues(): Unit =
    // tag::from-values[]
    // dataFrameOf(...) gives a header whose invoke takes the values, row after row
    val cities = ConstructionKt.dataFrameOf("city", "population", "area").invoke(
      "Zurich", 443_037, 87.88,
      "Geneva", 209_061, 15.93,
      "Basel", 177_571, 23.91,
    )
    // end::from-values[]
    assertEquals(3, cities.getRowCount)
    assertEquals(getKotlinClass(classOf[Integer]), cities.getColumnClass("population"))
    assertEquals(209_061, cities.getValueAt(1, "population"))

  @Test def fromColumns(): Unit =
    // tag::from-columns[]
    // a kotlin.Pair per column: doubles and ints held unboxed, strings in a dictionary
    val cities = ColumnStoreDataFrameKt.columnStoreOf(
      Pair("city", DataColumnKt.dataColumnOf(getKotlinClass(classOf[String]), List("Zurich", "Geneva", "Basel").asJava)),
      Pair("population", DataColumnKt.intColumnOf(443_037, 209_061, 177_571)),
      Pair("area", DataColumnKt.doubleColumnOf(87.88, 15.93, 23.91)),
    )
    // end::from-columns[]
    assertEquals(List("city", "population", "area"), cities.columns().asScala.toList)
    assertEquals(23.91, cities.getValueAt(2, "area"))

  @Test def builder(): Unit =
    // tag::builder[]
    // the class of each column is a KClass: getKotlinClass(classOf[...])
    val cities = ColumnStoreBuilder[String](
      Pair("city", getKotlinClass(classOf[String])),
      Pair("population", getKotlinClass(classOf[Integer])),
      Pair("area", getKotlinClass(classOf[java.lang.Double])),
    )
      .addRow("Zurich", 443_037, 87.88)
      .addRow("Geneva", 209_061, 15.93)
      .addRow("Basel", 177_571, null) // a missing value
      .build()
    // end::builder[]
    assertEquals(3, cities.getRowCount)
    assertNull(cities.getValueAt(2, "area"))

  @Test def fromCsv(): Unit =
    // tag::from-csv[]
    // DataFrame.readCsv is an extension of the companion: DataFrame.Companion comes first,
    // then every argument (Kotlin's default values are not seen from Scala)
    val sales = ReadCsvKt.readCsv(DataFrame.Companion, Data.salesCsv, ',', BasicAutoConverter())
    println(sales.columns())   // [date, region, city, product, units, price]
    println(sales.getRowCount) // 12
    // end::from-csv[]
    assertEquals(12, sales.getRowCount)
    assertEquals(List("date", "region", "city", "product", "units", "price"), sales.columns().asScala.toList)

  @Test def frame(): Unit =
    // tag::frame-of[]
    // org.molap.api.Frame (molap-api): columns named by strings, expressions as text
    val cities = Frame.Companion.of(
      Array("city", "population", "area"),
      Array[AnyRef](Array("Zurich", "Geneva", "Basel"), Array(443_037, 209_061, 177_571), Array(87.88, 15.93, 23.91)),
    )
    val sales = Frame.Companion.readCsv(Data.salesCsv, ',')
    println(sales.columnType("units")) // i32
    // end::frame-of[]
    assertEquals(3, cities.getRowCount)
    assertEquals("i32", cities.columnType("population"))
    assertEquals("f64", cities.columnType("area"))
    assertEquals("str", cities.columnType("city"))
    assertEquals(12, sales.getRowCount)
