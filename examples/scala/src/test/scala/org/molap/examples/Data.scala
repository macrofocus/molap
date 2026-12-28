/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.convert.BasicAutoConverter
import org.molap.csv.ReadCsvKt
import org.molap.dataframe.{ColumnSliceKt, DataFrame}

import scala.io.Source
import scala.util.Using

/** The data of the examples: a small table of sales, in the resources of the tests. */
object Data:
  /** The text of `sales.csv`: date, region, city, product, units, price (12 rows). */
  lazy val salesCsv: String = resource("sales.csv")

  /** The sales, read as the guide reads them in "Creating frames". */
  def sales(): DataFrame[Integer, String, AnyRef] =
    ReadCsvKt.readCsv(DataFrame.Companion, salesCsv, ',', BasicAutoConverter())

  def resource(name: String): String =
    Using.resource(Source.fromResource(name, getClass.getClassLoader))(_.mkString)

/** The values of a column, in the order of the rows. */
extension [C](df: DataFrame[?, C, ?]) def valuesOf(column: C): List[Any] = ColumnSliceKt.readValues(df, column).toList
