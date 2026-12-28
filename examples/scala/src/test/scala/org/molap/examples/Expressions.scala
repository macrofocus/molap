/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.molap.api.Frame
import org.molap.dataframe.WrappedDataFrame
import org.molap.expression.{ExpressionCalculatedColumn, ExpressionParser, ParseException}

class Expressions:
  private val sales = Data.sales()

  @Test def calculatedColumns(): Unit =
    // tag::expression-columns[]
    val df = WrappedDataFrame(sales)
    df.addOriginalColumns()
    df.addDerivedColumn(
      ExpressionCalculatedColumn("revenue", "units * price"),
      ExpressionCalculatedColumn("size", "IF units >= 5 THEN 'large' ELSE 'small'"),
      ExpressionCalculatedColumn("label", "UPPER(LEFT(city, 3)) + '-' + product"),
    )
    println(df.getValueAt(0, "revenue")) // 3600.0
    println(df.getValueAt(1, "size"))    // large
    println(df.getValueAt(0, "label"))   // ZUR-Laptop
    // end::expression-columns[]
    assertEquals(3600.0, df.getValueAt(0, "revenue"))
    assertEquals("large", df.getValueAt(1, "size"))
    assertEquals("ZUR-Laptop", df.getValueAt(0, "label"))

  @Test def frameExpressions(): Unit =
    // tag::frame-expressions[]
    // org.molap.api.Frame takes expressions as text, evaluated a whole column at a time
    val sales = Frame.Companion.readCsv(Data.salesCsv, ',')
    val df = sales
      .withColumn("revenue", "units * price")
      .withColumn("size", "IF units >= 5 THEN 'large' ELSE 'small'")
      .filter("revenue > 3000 AND region <> 'North'")
    println(df.toText(5))
    // end::frame-expressions[]
    assertEquals(List(3600.0, 6500.0, 4550.0), df.doubles("revenue").toList.take(3))
    assertEquals("large", df.value(1, "size"))
    assertTrue(df.values("region").forall(_ != "North"))

  @Test def errors(): Unit =
    // tag::parse-errors[]
    val error = assertThrows(classOf[ParseException], () => ExpressionParser.INSTANCE.parse("units * * price"))
    println(error.getPosition) // where in the text it failed
    // end::parse-errors[]
    assertEquals(8, error.getPosition)
