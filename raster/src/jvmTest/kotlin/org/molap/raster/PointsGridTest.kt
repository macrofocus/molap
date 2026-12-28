/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import org.molap.array.ArraySlice
import org.molap.zarr.FileZarrStore
import org.molap.zarr.ZarrDataset
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The grid of points that are the centers of its cells: the rows of a raster read as data (the
 * global store of 0..360 over two times), a grid of the land only (gaps along its axes), an irregular axis (a Gaussian
 * grid's latitudes); and what is not one: stations rounded to a tenth of a degree, points between the centers, too few
 * of the cells taken.
 */
class PointsGridTest {
    @Test
    fun theRowsOfARaster() = runBlocking {
        val dataset = ZarrDataset.open(FileZarrStore(File(javaClass.getResource("/zarr/global_v2.zarr")!!.toURI()).toPath()))
        val frame = dataset.toDataFrame(listOf("value"))
        assertEquals(2 * 73 * 144, frame.rowCount)
        fun column(name: String) = DoubleArray(frame.rowCount) { (frame.getValueAt(it, name) as Number).toDouble() }
        val longitudes = column("longitude")
        val latitudes = column("latitude")
        val grid = assertNotNull(PointsGrid.of(longitudes, latitudes))
        assertEquals(144 to 73, grid.grid.width to grid.grid.height)
        assertEquals(2.5, grid.latitudeStep, 1e-9)
        assertEquals(2.5, grid.longitudeStep, 1e-9)
        // From the north and the west, each row at the cell of its latitude and longitude, two rows a cell
        assertEquals(90.0, grid.grid.latitudes.first())
        assertEquals(-180.0, grid.grid.longitudes.first())
        for (row in 0 until frame.rowCount) {
            val cell = grid.cells[row]
            assertEquals(latitudes[row], grid.grid.latitudes[cell / 144], 1e-9)
            assertEquals(longitudes[row], grid.grid.longitudes[cell % 144], 1e-9)
        }
        assertTrue(grid.cells.groupBy { it }.values.all { it.size == 2 })
        // The longitudes of 0..360 as they are in the store: the same grid
        val raw = dataset["longitude"]!!.read(listOf(ArraySlice.all(144)))
        assertTrue(raw.any { it > 180 })
        val sameGrid = assertNotNull(PointsGrid.of(DoubleArray(frame.rowCount) { raw[((longitudes[it] + 360) % 360 / 2.5).toInt()] }, latitudes))
        assertTrue(sameGrid.cells.contentEquals(grid.cells))
    }

    @Test
    fun withGapsAndIrregular() {
        // The land only: a grid of 0.5 degree of which some columns and rows have no point at all
        val lons = ArrayList<Double>()
        val lats = ArrayList<Double>()
        for (r in 0 until 40) for (c in 0 until 60) {
            if (c in 20..24 || r in 10..12 || (r + c) % 3 == 0) continue
            lons += 5.0 + 0.5 * c; lats += 45.0 + 0.5 * r
        }
        val gaps = assertNotNull(PointsGrid.of(lons.toDoubleArray(), lats.toDoubleArray()))
        assertEquals(60 to 40, gaps.grid.width to gaps.grid.height)
        assertTrue(gaps.cells.all { it >= 0 })
        // A Gaussian grid's latitudes: steps a little apart
        val gaussian = DoubleArray(32) { 80.0 - it * 5.0 + 0.04 * kotlin.math.sin(it.toDouble()) }
        val irregular = assertNotNull(PointsGrid.of(DoubleArray(32 * 10) { (it % 10) * 5.0 }, DoubleArray(32 * 10) { gaussian[it / 10] }))
        assertEquals(10 to 32, irregular.grid.width to irregular.grid.height)
        for (i in 0 until 32) assertTrue(abs(irregular.grid.latitudes[i] - gaussian[i]) < 1e-12)
        // Without a place: no cell
        val some = assertNotNull(PointsGrid.of(doubleArrayOf(0.0, 1.0, 0.0, 1.0, Double.NaN), doubleArrayOf(0.0, 0.0, 1.0, 1.0, 5.0)))
        assertEquals(-1, some.cells[4])
    }

    @Test
    fun notGrids() {
        val random = Random(7)
        // Stations rounded to a tenth of a degree: on a lattice, a fourth of its cells, but scattered
        val n = 500
        assertNull(PointsGrid.of(DoubleArray(n) { (random.nextDouble(5.0, 11.0) * 10).toInt() / 10.0 }, DoubleArray(n) { (random.nextDouble(45.0, 48.0) * 10).toInt() / 10.0 }))
        // Points anywhere
        assertNull(PointsGrid.of(DoubleArray(n) { random.nextDouble(-180.0, 180.0) }, DoubleArray(n) { random.nextDouble(-90.0, 90.0) }))
        // A point between the centers of a grid
        val lons = DoubleArray(100) { (it % 10).toDouble() }
        val lats = DoubleArray(100) { (it / 10).toDouble() }
        assertNotNull(PointsGrid.of(lons, lats))
        lons[55] = 5.5
        assertNull(PointsGrid.of(lons, lats))
        // A single row, or more cells than allowed
        assertNull(PointsGrid.of(DoubleArray(10) { it.toDouble() }, DoubleArray(10) { 0.0 }))
        assertNull(PointsGrid.of(DoubleArray(100) { (it % 10).toDouble() }, DoubleArray(100) { (it / 10).toDouble() }, maxCells = 50))
    }
}
