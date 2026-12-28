/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import kotlinx.coroutines.runBlocking
import org.macrofocus.kts.io.WKTReader
import kotlin.math.abs
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Grids whose latitudes and longitudes are stored as floats of 32 bits, as HYDE 3.5's 5′ grid:
 * snapped to the grid of 1/12° they stand for by [Raster.of], kept as they are with `snap = false` or when they
 * are not floats or not even.
 */
class SnappedGridTest {
    /** The centers of a global 5′ grid accumulated in floats (as a float32 writer may): off by up to 3e-3°. */
    private fun floatCenters(n: Int, first: Float, step: Float): DoubleArray {
        var x = first
        return DoubleArray(n) { (if (it == 0) x else { x += step; x }).toDouble() }
    }

    private val lons = floatCenters(4320, -179.958333f, 1f / 12)
    private val lats = floatCenters(2160, 89.958333f, -1f / 12)

    private fun raster(lats: DoubleArray, lons: DoubleArray, snap: Boolean = true): Raster = runBlocking {
        val lat = MemoryVariable("lat", listOf("lat"), intArrayOf(lats.size), lats, mapOf("units" to "degrees_north"))
        val lon = MemoryVariable("lon", listOf("lon"), intArrayOf(lons.size), lons, mapOf("units" to "degrees_east"))
        val values = MemoryVariable("population", listOf("lat", "lon"), intArrayOf(lats.size, lons.size), DoubleArray(lats.size * lons.size) { 1.0 })
        Raster.of(MemoryArrayDataset("hyde", listOf(lat, lon, values)), values, snap)!!
    }

    @Test
    fun floatCoordinatesAreOff() {
        // What the grid would be without snapping: centers up to about 1e-4° off, so cells of unequal widths
        assertTrue(lons.indices.maxOf { abs(lons[it] - (-180 + (it + 0.5) / 12)) } > 1e-5)
    }

    @Test
    fun edgesAtMultiplesOfTheStep() {
        val grid = raster(lats, lons).grid as RasterGrid.LonLat
        for (i in grid.longitudes.indices) assertEquals(-180 + (i + 0.5) / 12, grid.longitudes[i], 1e-12)
        for (i in grid.latitudes.indices) assertEquals(90 - (i + 0.5) / 12, grid.latitudes[i], 1e-12)
        assertContentEquals(doubleArrayOf(-180.0, -90.0, 180.0, 90.0), grid.bounds.map { round(it * 1e9) / 1e9 }.toDoubleArray())
        assertTrue(grid.isGlobal)
    }

    /** A square on the edges of cells covers each of its 6 × 6 cells whole. */
    @Test
    fun cellAlignedCoverage() {
        val square = WKTReader().read("POLYGON ((10 45, 10.5 45, 10.5 45.5, 10 45.5, 10 45))")
        val snapped = raster(lats, lons).grid.coverage(square)
        assertEquals(36, snapped.fractions.size, snapped.fractions.toList().toString())
        // Whole within the rounding of the clipping (1e-11); 0.98 and 0.02 at the edges unsnapped
        for (f in snapped.fractions) assertEquals(1.0, f, 1e-9)
        // As stored, the cells along its edges are cut
        val stored = raster(lats, lons, snap = false).grid.coverage(square)
        assertTrue(stored.fractions.size > 36 || stored.fractions.any { abs(it - 1) > 1e-6 })
    }

    @Test
    fun keptAsTheyAre() {
        // Doubles (not all floats), a step that is not 1/k of a degree, uneven floats
        val doubles = DoubleArray(10) { 0.1 + it / 3.0 }
        assertNull(Raster.snapped(doubles))
        assertNull(Raster.snapped(DoubleArray(10) { (0.1f + it * 0.3f).toDouble() }))
        assertNull(Raster.snapped(DoubleArray(10) { (it / 12.0 + if (it == 5) 0.02 else 0.0).toFloat().toDouble() }))
        // Without snapping, the coordinates as stored
        val grid = raster(lats, lons, snap = false).grid as RasterGrid.LonLat
        assertContentEquals(lons, grid.longitudes)
        // Centers on multiples of the step (the edges halfway): kept there
        val onMultiples = Raster.snapped(DoubleArray(24) { (-1 + it / 12.0).toFloat().toDouble() })!!
        for (i in 0 until 24) assertEquals(-1 + i / 12.0, onMultiples[i], 1e-14)
    }
}
