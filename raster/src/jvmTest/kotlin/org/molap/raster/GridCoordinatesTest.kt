/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import kotlinx.coroutines.runBlocking
import org.macrofocus.kts.io.WKTReader
import org.molap.geometry.CoordinateSystem
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Zones and points in the coordinates of a projected grid ([zonal], [valuesAt] with the grid's crs), as the raster
 * benchmark gives them: taken as they are, so that a rectangle on the edges of cells covers whole cells, and a point
 * falls into the cell holding it; in another object of the same system, transformed to about the same.
 */
class GridCoordinatesTest {
    private val crs = CoordinateSystem.epsg(2056)
    private val grid = RasterGrid.projected(crs, 2_600_000.0, 1_200_000.0, 2_640_000.0, 1_230_000.0, 40, 30)

    /** The value of the cell at [row] (from the north) and [column] (from the west): NaN in a few. */
    private fun value(row: Int, column: Int): Double = if ((row + column) % 7 == 0) Double.NaN else row * 100.0 + column

    private val raster = runBlocking { MemoryRaster.of(grid, DoubleArray(30 * 40) { value(it / 40, it % 40) }, "v") }

    private fun rectangle(west: Double, south: Double, east: Double, north: Double) =
        WKTReader().read("POLYGON(($west $south, $east $south, $east $north, $west $north, $west $south))")

    @Test
    fun zonesOnTheEdgesOfCellsCoverWholeCells() = runBlocking {
        // Columns 3..9 and rows 5..11 (from the north): x 2,603,000..2,610,000, y 1,218,000..1,225,000
        val zones = listOf(rectangle(2_603_000.0, 1_218_000.0, 2_610_000.0, 1_225_000.0), rectangle(2_600_000.0, 1_200_000.0, 2_640_000.0, 1_230_000.0))
        val statistics = listOf(ZonalStatistic.COUNT, ZonalStatistic.SUM, ZonalStatistic.MEAN, ZonalStatistic.MIN, ZonalStatistic.MAX)
        val ours = raster.zonal(zones, statistics, crs = grid.crs)
        for ((z, cells) in listOf((5..11) to (3..9), (0 until 30) to (0 until 40)).withIndex()) {
            val values = cells.first.flatMap { r -> cells.second.map { c -> value(r, c) } }.filter { !it.isNaN() }
            assertEquals(values.size.toDouble(), ours.getValue(ZonalStatistic.COUNT)[z], "count of zone $z")
            assertEquals(values.sum(), ours.getValue(ZonalStatistic.SUM)[z], 1e-9, "sum of zone $z")
            assertEquals(values.average(), ours.getValue(ZonalStatistic.MEAN)[z], 1e-9, "mean of zone $z")
            assertEquals(values.min(), ours.getValue(ZonalStatistic.MIN)[z], "min of zone $z")
            assertEquals(values.max(), ours.getValue(ZonalStatistic.MAX)[z], "max of zone $z")
        }
        // The same system, another object: transformed, about the same
        val transformed = raster.zonal(zones, statistics, crs = CoordinateSystem.epsg(2056))
        for (statistic in statistics) for (z in zones.indices) {
            val want = ours.getValue(statistic)[z]
            assertTrue(abs(transformed.getValue(statistic)[z] - want) <= 1e-6 * maxOf(1.0, abs(want)), "$statistic of zone $z transformed")
        }
    }

    @Test
    fun pointsFallIntoTheCellsHoldingThem() = runBlocking {
        val xs = doubleArrayOf(2_601_000.5, 2_603_999.9, 2_639_999.0, 2_620_500.0, 2_599_999.0)
        val ys = doubleArrayOf(1_229_999.5, 1_224_000.1, 1_200_001.0, 1_215_500.0, 1_215_000.0)
        val ours = raster.valuesAt(xs, ys, crs = grid.crs)
        val want = doubleArrayOf(value(0, 1), value(5, 3), value(29, 39), value(14, 20), Double.NaN)
        for (i in xs.indices) assertEquals(want[i], ours[i], "point $i")
        val transformed = raster.valuesAt(xs, ys, crs = CoordinateSystem.epsg(2056))
        for (i in xs.indices) assertEquals(want[i], transformed[i], "point $i transformed")
    }
}
