/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import org.molap.geotiff.GeoTiffDataset
import org.molap.io.ByteArraySource
import kotlinx.coroutines.runBlocking
import org.molap.geometry.CoordinateSystem
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.measureTime

/**
 * A projected raster draped over the maps (LonLatDrape): the LV95 GeoTIFF on its grid of latitudes and longitudes, crisp
 * as resample's NEAREST and smooth as its BILINEAR (ResampleTest: as xarray), the outer half cells and the cells next to
 * a hole by the nearest cell, so that the raster keeps its extent; the cells placed once for the slices of a grid, on a
 * mesh checked against the exact places (a grid of 2,000 x 2,000 cells of LV95 timed: placed in about 0.2 s, rather
 * than 3.6 s every cell exactly, a slice draped in 0.1 s).
 */
class LonLatDrapeTest {
    private fun lv95(): Raster = runBlocking {
        val bytes = File(javaClass.getResource("/geotiff/lv95.tif")!!.toURI()).readBytes()
        val dataset = GeoTiffDataset.open(ByteArraySource(bytes), "lv95.tif")
        Raster.of(dataset, Raster.variables(dataset).first())!!
    }

    @Test
    fun asResample() = runBlocking {
        val raster = lv95()
        val grid = raster.grid as RasterGrid.Projected
        for (band in 0..1) {
            val slice = raster.slice(mapOf("band" to band))
            val crisp = LonLatDrape(grid).let { it.drape(slice) }
            val smooth = LonLatDrape(grid, smooth = true).drape(slice)
            val target = crisp.grid as RasterGrid.LonLat
            val nearest = raster.resample(target, Resampling.NEAREST).window(mapOf("band" to band), 0 until target.height, 0 until target.width)
            val bilinear = raster.resample(target, Resampling.BILINEAR).window(mapOf("band" to band), 0 until target.height, 0 until target.width)
            var smoothed = 0
            for (k in nearest.indices) {
                val n = nearest[k]
                assertTrue(crisp.values[k].toDouble() == n || (n.isNaN() && crisp.values[k].isNaN()), "Crisp at $k: ${crisp.values[k]}, $n")
                val want = if (!bilinear[k].isNaN()) bilinear[k] else n
                // The cells placed on a mesh (a ten-thousandth of a cell from resample's exact places), the value 20 a row
                assertTrue(abs(smooth.values[k] - want) < 0.05 || (want.isNaN() && smooth.values[k].isNaN()), "Smooth at $k: ${smooth.values[k]}, $want")
                if (!bilinear[k].isNaN() && bilinear[k] != n) smoothed++
            }
            // The same extent, the same hole (the cell without a value at the north-west corner); smoothed inside
            assertEquals(crisp.values.count { it.isNaN() }, smooth.values.count { it.isNaN() }, "Band $band: the same cells without a value")
            assertTrue(smoothed > nearest.size / 4, "Band $band: smoothed $smoothed")
            assertEquals(slice.min to slice.max, crisp.min to crisp.max)
        }
    }

    /** The slices of a large grid: placed once (each cell's center transformed), then each slice taken onto it. */
    @Test
    fun placedOnce() {
        val n = 2000
        val grid = RasterGrid.projected(CoordinateSystem.epsg(2056), 2_480_000.0, 1_070_000.0, 2_840_000.0, 1_300_000.0, n, n)
        val values = FloatArray(n * n) { (it % n + it / n).toFloat() }
        val slice = RasterSlice(n, n, values, grid, 0.0, 2.0 * n)
        lateinit var drape: LonLatDrape
        val placing = measureTime { drape = LonLatDrape(grid, smooth = true) }
        lateinit var draped: RasterSlice
        val draping = measureTime { draped = drape.drape(slice) }
        println("A grid of $n x $n of LV95 onto ${drape.target.width} x ${drape.target.height}: placed in $placing, a slice draped in $draping")
        assertTrue(draped.values.count { !it.isNaN() } > n * n / 2)
    }
}
