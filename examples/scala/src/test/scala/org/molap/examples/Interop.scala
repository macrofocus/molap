/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.molap.dataframe.{DataFrame, DataRow, GroupBy, GroupByKt, OperationsKt}

// tag::scala-extensions[]
// MOLAP's Kotlin extension functions are static methods of classes named after their files (OperationsKt…):
// a few Scala 3 extension methods give them back the dotted syntax they have in Kotlin
object MolapSyntax:
  extension [R, C, V](df: DataFrame[R, C, V])
    def filter(predicate: DataRow[R, C] => Boolean): DataFrame[R, C, V] = OperationsKt.filter(df, row => predicate(row))
    def sortBy(columns: C*): DataFrame[R, C, V] = OperationsKt.sortBy(df, columns*)
    def take(n: Int): DataFrame[R, C, V] = OperationsKt.take(df, n)
    def groupBy(keys: C*): GroupBy[C] = GroupByKt.groupBy(df, keys*)
// end::scala-extensions[]

class Interop:
  private val sales = Data.sales()

  @Test def extensions(): Unit =
    // tag::scala-syntax[]
    import MolapSyntax.*

    val bigOrders = sales.filter(_.int("units", 0) >= 5).sortBy("city").take(3)
    val unitsByRegion = sales.groupBy("region").sum("units")
    // end::scala-syntax[]
    assertEquals(List("Basel", "Geneva", "Geneva"), bigOrders.valuesOf("city"))
    assertEquals(List(15L, 22L, 8L, 10L), unitsByRegion.valuesOf("units"))
