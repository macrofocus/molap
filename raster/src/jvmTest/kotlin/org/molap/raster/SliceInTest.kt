/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import org.molap.geotiff.GeoTiffDataset
import org.molap.io.ByteArraySource
import org.molap.zarr.FileZarrStore
import org.molap.zarr.ZarrDataset
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The part of a raster under a box of longitudes and latitudes (sliceIn: what a map shows as it is zoomed in): its cells
 * as the whole slice has them there; blocks of cells averaged from the corner of the part when it has too many; the
 * finest overview of a GeoTIFF that fits; a projected grid under a box; a grid of 0..360 under a box across Greenwich.
 */
class SliceInTest {
    private fun zarr(path: String, variable: String) = runBlocking {
        val dataset = ZarrDataset.open(FileZarrStore(File(javaClass.getResource(path)!!.toURI()).toPath()))
        Raster.of(dataset, dataset[variable]!!)!!
    }

    private fun tiff(path: String) = runBlocking {
        val dataset = GeoTiffDataset.open(ByteArraySource(File(javaClass.getResource(path)!!.toURI()).readBytes()), path.substringAfterLast('/'))
        Raster.of(dataset, Raster.variables(dataset).first())!!
    }

    private fun same(a: Float, b: Float, what: String) = assertTrue(a == b || (a.isNaN() && b.isNaN()) || abs(a - b) < 1e-4f, "$what: $a, $b")

    @Test
    fun aPartAsTheWholeHasIt() = runBlocking {
        val raster = zarr("/zarr/global_v2.zarr", "value")
        val whole = raster.slice(mapOf("time" to 1))
        // Europe, across Greenwich (the grid's longitudes of 0..360 turned)
        val part = assertNotNull(raster.sliceIn(mapOf("time" to 1), -10.0, 35.0, 30.0, 60.0))
        val grid = part.grid as RasterGrid.LonLat
        assertTrue(grid.longitudes.first() <= -10.0 + 2.5 && grid.longitudes.last() >= 30.0 - 2.5, "${grid.longitudes.first()}..${grid.longitudes.last()}")
        assertTrue(grid.latitudes.last() <= 35.0 + 2.5 && grid.latitudes.first() >= 60.0 - 2.5)
        val (rows, columns) = assertNotNull(raster.grid.cellsIn(-10.0, 35.0, 30.0, 60.0))
        assertEquals(columns.count() to rows.count(), part.width to part.height)
        for (r in 0 until part.height) for (c in 0 until part.width) same(part[r, c], whole[rows.first + r, columns.first + c], "Cell $r, $c")
        // Too many cells: blocks of the part from its north-west corner
        val blocks = assertNotNull(raster.sliceIn(mapOf("time" to 1), -10.0, 35.0, 30.0, 60.0, maxCells = 40))
        val factor = (part.width + blocks.width - 1) / blocks.width
        assertTrue(blocks.width * blocks.height <= 60 && factor > 1, "${blocks.width} x ${blocks.height}")
        for (r in 0 until blocks.height) for (c in 0 until blocks.width) {
            var sum = 0.0
            var count = 0
            for (y in r * factor until minOf(part.height, (r + 1) * factor)) for (x in c * factor until minOf(part.width, (c + 1) * factor)) {
                val v = part[y, x]
                if (!v.isNaN()) { sum += v; count++ }
            }
            same(blocks[r, c], (sum / count).toFloat(), "Block $r, $c")
        }
        // Beside the grid of a region: nothing
        val climate = zarr("/zarr/climate_v3.zarr", "t2m")
        assertNull(climate.sliceIn(mapOf("time" to 0), 100.0, 0.0, 110.0, 10.0))
    }

    /** A Cloud Optimized GeoTIFF with overviews: the part read from the finest overview whose cells there fit. */
    @Test
    fun theFinestLevelThatFits() = runBlocking {
        val raster = tiff("/geotiff/wgs84_cog.tif")
        assertTrue(raster.levels.isNotEmpty(), "Overviews")
        val full = assertNotNull(raster.sliceIn(emptyMap(), 0.0, 0.0, 40.0, 20.0))
        assertEquals(40 to 20, full.width to full.height)
        val coarser = assertNotNull(raster.sliceIn(emptyMap(), 0.0, 0.0, 40.0, 20.0, maxCells = 400))
        val level = raster.levels.first { it.grid.cellsIn(0.0, 0.0, 40.0, 20.0)!!.let { (r, c) -> r.count() * c.count() <= 400 } }
        val (rows, columns) = level.grid.cellsIn(0.0, 0.0, 40.0, 20.0)!!
        assertEquals(columns.count() to rows.count(), coarser.width to coarser.height)
        assertTrue(coarser.width < full.width)
        // The values of that overview there
        val window = level.window(emptyMap(), rows, columns)
        for (k in window.indices) same(coarser.values[k], window[k].toFloat(), "Cell $k")
    }

    /** The LV95 GeoTIFF under a box of latitudes and longitudes around a part of it. */
    @Test
    fun aProjectedGrid() = runBlocking {
        val raster = tiff("/geotiff/lv95.tif")
        val grid = raster.grid as RasterGrid.Projected
        // The cells of rows 10 to 19 and columns 10 to 29, as longitudes and latitudes
        val sw = grid.crs.toWgs84(grid.xs[10], grid.ys[19])
        val ne = grid.crs.toWgs84(grid.xs[29], grid.ys[10])
        val part = assertNotNull(raster.sliceIn(mapOf("band" to 1), sw[0], sw[1], ne[0], ne[1]))
        val (rows, columns) = assertNotNull(grid.cellsIn(sw[0], sw[1], ne[0], ne[1]))
        assertTrue(rows.first <= 10 && rows.last >= 19 && columns.first <= 10 && columns.last >= 29, "$rows, $columns")
        assertTrue(rows.count() < 30 || columns.count() < 40, "A part")
        val whole = raster.slice(mapOf("band" to 1))
        for (r in 0 until part.height) for (c in 0 until part.width) same(part[r, c], whole[rows.first + r, columns.first + c], "Cell $r, $c")
        assertTrue(part.grid is RasterGrid.Projected)
    }
}
