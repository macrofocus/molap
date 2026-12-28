/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import org.molap.zarr.FileZarrStore
import org.molap.zarr.MemoryZarrStore
import org.molap.zarr.ZarrDataset
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Rasters on grids of latitudes and longitudes (of Zarr stores) read as images: north up, west left, longitudes in -180..180. */
class RasterTest {
    private fun dataset(name: String) = runBlocking { ZarrDataset.open(FileZarrStore(File(javaClass.getResource("/zarr/$name")!!.toURI()).toPath())) }

    @Test
    fun regional() = runBlocking {
        // climate: (time, lat, lon), latitudes from the north already, longitudes 5.75..10.75
        val dataset = dataset("climate_v3.zarr")
        assertEquals(listOf("t2m", "tp"), Raster.variables(dataset).map { it.name })
        val raster = Raster.of(dataset, dataset["t2m"]!!)!!
        assertEquals(listOf("time"), raster.others)
        val slice = raster.slice(mapOf("time" to 2))
        assertEquals(21, slice.width)
        assertEquals(11, slice.height)
        assertEquals(48.0, (slice.grid as RasterGrid.LonLat).latitudes.first())
        assertEquals(5.75, slice.grid.longitudes.first())
        for (y in 0 until 11) for (x in 0 until 21) {
            assertTrue(abs(slice[y, x] - (10.0 + 0.5 * 2 - 0.25 * y + 0.1 * x)) < 0.006, "[$y, $x] = ${slice[y, x]}")
        }
        // Bounds half a cell (0.25 degree) beyond the outer centers
        assertEquals(listOf(5.625, 45.375, 10.875, 48.125), slice.bounds.toList())
        assertTrue(abs(slice.valueAt(47.0, 8.0) - (10.0 + 1 - 0.25 * 4 + 0.1 * 9)) < 0.006)
        assertTrue(slice.valueAt(40.0, 8.0).isNaN())
        assertTrue(slice.min < slice.max)
    }

    @Test
    fun global() = runBlocking {
        // global: (time, longitude, latitude), latitudes from the south, longitudes 0..357.5
        val dataset = dataset("global_v2.zarr")
        val raster = Raster.of(dataset, dataset["value"]!!)!!
        assertTrue(raster.isGlobal)
        val slice = raster.slice(mapOf("time" to 1))
        assertEquals(144, slice.width)
        assertEquals(73, slice.height)
        assertEquals(90.0, (slice.grid as RasterGrid.LonLat).latitudes.first())
        assertEquals(-180.0, slice.grid.longitudes.first())
        assertEquals(177.5, slice.grid.longitudes.last())
        // value = latitude + longitude / 1000 + 100 time, the longitude as stored (0..360)
        fun expected(lat: Double, lon: Double) = lat + (if (lon < 0) lon + 360 else lon) / 1000 + 100
        for (r in listOf(0, 10, 72)) for (c in listOf(0, 1, 71, 72, 143)) {
            val want = expected(slice.grid.latitudes[r], slice.grid.longitudes[c])
            assertTrue(abs(slice[r, c] - want) < 1e-3, "[$r, $c] at ${slice.grid.latitudes[r]}, ${slice.grid.longitudes[c]} = ${slice[r, c]}, $want expected")
        }
        assertTrue(abs(slice.valueAt(-45.0, -90.0) - expected(-45.0, -90.0)) < 1e-3)
        // Every other cell
        val coarse = raster.slice(mapOf("time" to 0), stride = 2)
        assertEquals(72, coarse.width)
        assertEquals(37, coarse.height)
    }

    @Test
    fun acrossTheAntimeridian() = runBlocking {
        // A Pacific raster from 120 to 240 degrees east: not split in two by bringing it to -180..180
        val raster = pacific((0 until 13).map { 120.0 + 10 * it })
        assertEquals(120.0, (raster.grid as RasterGrid.LonLat).longitudes.first())
        assertEquals(240.0, raster.grid.longitudes.last())
        assertEquals(3.0, raster.slice()[0, 3].toDouble())
    }

    /**
     * The same raster in longitudes of -180 to 180 (120 to 180, then -170 to -120): taken to 120..240, not one grid of
     * -170 to 180 with a gap of 290 degrees whose cells would cover Europe.
     */
    @Test
    fun acrossTheAntimeridianFromMinus180() = runBlocking {
        val raster = pacific((0 until 13).map { 120.0 + 10 * it }.map { if (it > 180.0) it - 360.0 else it })
        val grid = raster.grid as RasterGrid.LonLat
        assertEquals((0 until 13).map { 120.0 + 10 * it }, grid.longitudes.toList())
        assertTrue(!raster.isGlobal)
        val slice = raster.slice()
        // The values in the order of the longitudes: 190 (stored as -170) after 180
        assertEquals((0 until 13).map { it.toDouble() }, (0 until 13).map { slice[0, it].toDouble() })
        // Nothing over Europe; the cell of 190 E (170 W) there
        assertTrue(raster.valuesAt(doubleArrayOf(8.0), doubleArrayOf(10.0))[0].isNaN())
        assertEquals(7.0, raster.valuesAt(doubleArrayOf(-170.0), doubleArrayOf(10.0))[0])
    }

    /** A raster of 2 latitudes (10 and 0 N) and the longitudes [lons], its value the position of the cell in its array. */
    private suspend fun pacific(lons: List<Double>): Raster {
        fun json(text: String) = text.encodeToByteArray()
        fun doubles(values: List<Double>) = java.nio.ByteBuffer.allocate(8 * values.size).order(java.nio.ByteOrder.LITTLE_ENDIAN).also { b -> values.forEach { b.putDouble(it) } }.array()
        val store = MemoryZarrStore(mapOf(
            ".zgroup" to json("""{"zarr_format": 2}"""),
            "lon/.zarray" to json("""{"shape": [13], "chunks": [13], "dtype": "<f8", "fill_value": null, "order": "C", "filters": null, "compressor": null, "zarr_format": 2}"""),
            "lon/.zattrs" to json("""{"_ARRAY_DIMENSIONS": ["lon"], "units": "degrees_east"}"""),
            "lon/0" to doubles(lons),
            "lat/.zarray" to json("""{"shape": [2], "chunks": [2], "dtype": "<f8", "fill_value": null, "order": "C", "filters": null, "compressor": null, "zarr_format": 2}"""),
            "lat/.zattrs" to json("""{"_ARRAY_DIMENSIONS": ["lat"], "units": "degrees_north"}"""),
            "lat/0" to doubles(listOf(10.0, 0.0)),
            "v/.zarray" to json("""{"shape": [2, 13], "chunks": [2, 13], "dtype": "<f8", "fill_value": null, "order": "C", "filters": null, "compressor": null, "zarr_format": 2}"""),
            "v/.zattrs" to json("""{"_ARRAY_DIMENSIONS": ["lat", "lon"]}"""),
            "v/0.0" to doubles((0 until 26).map { it.toDouble() }),
        ))
        val dataset = ZarrDataset.open(store)
        return Raster.of(dataset, dataset["v"]!!)!!
    }
}
