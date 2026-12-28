/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.dataframe.dataFrameOf
import org.molap.dataframe.dropNA
import org.molap.dataframe.dropNaNs
import org.molap.dataframe.dropNulls
import org.molap.dataframe.fillNA
import org.molap.dataframe.backward
import org.molap.dataframe.fillNulls
import org.molap.dataframe.forward
import org.molap.dataframe.interpolate
import org.molap.dataframe.withMean
import org.molap.dataframe.isNullable
import org.molap.dataframe.mean
import org.molap.dataframe.over
import org.molap.dataframe.sum
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MissingValues {
    // tag::data[]
    val readings = dataFrameOf("station", "temperature", "rain")(
        "Zurich", 3.5, 1.2,
        "Bern", null, 0.0,
        "Basel", Double.NaN, null,
        "Geneva", 6.0, 2.4,
    )
    // end::data[]

    @Test
    fun drop() {
        // tag::drop[]
        val withTemperature = readings.dropNulls("temperature")     // Basel's NaN kept
        val complete = readings.dropNA()                             // null or NaN in any column: dropped
        // end::drop[]
        assertEquals(3, withTemperature.rowCount)
        assertEquals(listOf("Zurich", "Geneva"), complete.valuesOf("station"))
    }

    @Test
    fun fill() {
        // tag::fill[]
        val zeros = readings.fillNulls("rain").withValue(0.0)
        val average = readings.dropNA("temperature").mean("temperature")       // 4.75
        val filled = readings.fillNA("temperature").withValue(average)
        val byRow = readings.fillNA("temperature").with { row, _ -> if (row["station"] == "Bern") 4.0 else 5.0 }
        // end::fill[]
        assertEquals(0.0, zeros.getValueAt(2, "rain"))
        assertEquals(listOf(3.5, 4.75, 4.75, 6.0), filled.valuesOf("temperature"))
        assertEquals(listOf(3.5, 4.0, 5.0, 6.0), byRow.valuesOf("temperature"))
    }

    @Test
    fun statistics() {
        // tag::statistics-skip[]
        // statistics leave the nulls out; NaN is a number, which makes them NaN
        println(readings.sum("rain"))                                   // 3.6
        println(readings.mean("temperature"))                           // NaN
        println(readings.dropNaNs("temperature").mean("temperature"))   // 4.75
        println(readings.isNullable("rain"))                            // true
        // end::statistics-skip[]
        assertEquals(3.6, readings.sum("rain"), 1e-9)
        assertTrue(readings.mean("temperature").isNaN())
        assertEquals(4.75, readings.dropNaNs("temperature").mean("temperature"))
        assertEquals(true, readings.isNullable("rain"))
    }

    @Test
    fun strategies() {
        // tag::fill-strategies[]
        val meter = dataFrameOf("hour", "kwh")(
            0, 1.0,
            1, null,
            2, null,
            3, 4.0,
            4, null,
        )
        val forward = meter.fillNulls("kwh").forward()             // 1, 1, 1, 4, 4
        val once = meter.fillNulls("kwh").forward(limit = 1)       // 1, 1, null, 4, 4
        val backward = meter.fillNulls("kwh").backward()           // 1, 4, 4, 4, null
        val mean = meter.fillNulls("kwh").withMean()               // 1, 2.5, 2.5, 4, 2.5
        val line = meter.interpolate("kwh")                        // 1, 2, 3, 4, null
        // end::fill-strategies[]
        assertEquals(listOf<Any?>(1.0, 1.0, 1.0, 4.0, 4.0), forward.valuesOf("kwh"))
        assertEquals(listOf<Any?>(1.0, 1.0, null, 4.0, 4.0), once.valuesOf("kwh"))
        assertEquals(listOf<Any?>(1.0, 4.0, 4.0, 4.0, null), backward.valuesOf("kwh"))
        assertEquals(listOf<Any?>(1.0, 2.5, 2.5, 4.0, 2.5), mean.valuesOf("kwh"))
        assertEquals(listOf<Any?>(1.0, 2.0, 3.0, 4.0, null), line.valuesOf("kwh"))
    }

    @Test
    fun withinGroups() {
        // tag::fill-groups[]
        val meters = dataFrameOf("sensor", "hour", "kwh")(
            "a", 1, 1.0,
            "b", 1, 5.0,
            "a", 2, null,
            "b", 2, null,
            "a", 3, 3.0,
        )
        // within each sensor, the rows staying in their order
        val carried = meters.over("sensor").fillForward("kwh")     // 1, 5, 1, 5, 3
        val between = meters.over("sensor").interpolate("kwh")     // 1, 5, 2, null, 3
        // end::fill-groups[]
        assertEquals(listOf<Any?>(1.0, 5.0, 1.0, 5.0, 3.0), carried.valuesOf("kwh"))
        assertEquals(listOf<Any?>(1.0, 5.0, 2.0, null, 3.0), between.valuesOf("kwh"))
    }
}
