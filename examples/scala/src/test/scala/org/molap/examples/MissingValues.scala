/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.molap.api.Frame
import org.molap.dataframe.{ColumnSliceKt, ConstructionKt, UpdatesKt}

class MissingValues:
  // tag::data[]
  private val readings = ConstructionKt.dataFrameOf("station", "temperature", "rain").invoke(
    "Zurich", 3.5, 1.2,
    "Bern", null, 0.0,
    "Basel", Double.NaN, null,
    "Geneva", 6.0, 2.4,
  )
  // end::data[]

  @Test def drop(): Unit =
    // tag::drop[]
    val withTemperature = UpdatesKt.dropNulls(readings, "temperature") // Basel's NaN kept
    val complete = UpdatesKt.dropNA(readings)                         // null or NaN in any column: dropped
    // end::drop[]
    assertEquals(3, withTemperature.getRowCount)
    assertEquals(List("Zurich", "Geneva"), complete.valuesOf("station"))

  @Test def fill(): Unit =
    // tag::fill[]
    val zeros = UpdatesKt.fillNulls(readings, "rain").withValue(0.0)
    val average = ColumnSliceKt.mean(UpdatesKt.dropNA(readings, "temperature"), "temperature") // 4.75
    val filled = UpdatesKt.fillNA(readings, "temperature").withValue(average)
    // end::fill[]
    assertEquals(0.0, zeros.getValueAt(2, "rain"))
    assertEquals(List(3.5, 4.75, 4.75, 6.0), filled.valuesOf("temperature"))

  @Test def statistics(): Unit =
    // tag::statistics-skip[]
    // statistics leave the nulls out; NaN is a number, which makes them NaN
    println(ColumnSliceKt.sum(readings, "rain"))          // 3.6
    println(ColumnSliceKt.mean(readings, "temperature"))  // NaN
    // end::statistics-skip[]
    assertEquals(3.6, ColumnSliceKt.sum(readings, "rain"), 1e-9)
    assertTrue(ColumnSliceKt.mean(readings, "temperature").isNaN)

  @Test def frameNulls(): Unit =
    // tag::frame-nulls[]
    val readings = Frame.Companion.readCsv("station,temperature,rain\nZurich,3.5,1.2\nBern,,0.0\nBasel,2.0,\n", ',')
    val dry = readings.fillNull("rain", 0.0)
    val measured = readings.dropNulls("temperature")
    // end::frame-nulls[]
    assertEquals(0.0, dry.value(2, "rain"))
    assertEquals(2, measured.getRowCount)
