/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import org.molap.geotiff.GeoTiffDataset
import org.molap.zarr.FileZarrStore
import org.molap.zarr.ZarrDataset
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.molap.geometry.CoordinateSystem
import org.molap.io.ByteArraySource
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Rasters taken onto other grids (resample) as the oracles of resources/resample (generate.py) take them: the climate
 * store (latitudes and longitudes, a missing value) onto a finer grid beyond it and onto a grid of 5 km in Swiss LV95,
 * and the LV95 GeoTIFF onto finer and coarser grids of latitudes and longitudes; the nearest cell as xarray's
 * sel(method="nearest") within half a cell, bilinear as its interp, the average as exactextract's mean of the cells
 * under each cell. Then a raster taken onto the grid of another, read window by window as it, and combined with it.
 */
class ResampleTest {
    private val expected: JsonObject = Json.parseToJsonElement(javaClass.getResource("/resample/expected.json")!!.readText()).jsonObject

    private fun climate() = runBlocking {
        val dataset = ZarrDataset.open(FileZarrStore(File(javaClass.getResource("/zarr/climate_v3.zarr")!!.toURI()).toPath()))
        Raster.of(dataset, dataset["t2m"]!!)!!
    }

    private fun lv95() = runBlocking {
        val bytes = File(javaClass.getResource("/geotiff/lv95.tif")!!.toURI()).readBytes()
        val dataset = GeoTiffDataset.open(ByteArraySource(bytes), "lv95.tif")
        Raster.of(dataset, Raster.variables(dataset).first())!!
    }

    private val lv95System = CoordinateSystem.epsg(2056)

    private fun cells(json: kotlinx.serialization.json.JsonElement): DoubleArray =
        json.jsonArray.flatMap { row -> row.jsonArray.map { if (it is JsonNull) Double.NaN else it.jsonPrimitive.double } }.toDoubleArray()

    @Test
    fun asTheOracles() = runBlocking {
        val climate = climate()
        val lv95 = lv95()
        val cases = listOf(
            Triple("climate to lonlat", climate to mapOf("time" to 0), RasterGrid.lonLat(5.51, 45.31, 11.11, 48.31, 56, 30)),
            Triple("climate to lv95", climate to mapOf("time" to 0), RasterGrid.projected(lv95System, 2500000.0, 1080000.0, 2800000.0, 1300000.0, 60, 44)),
            Triple("lv95 to lonlat", lv95 to mapOf("band" to 0), RasterGrid.lonLat(7.436, 46.922, 7.494, 46.954, 116, 64)),
            Triple("lv95 to coarse lonlat", lv95 to mapOf("band" to 0), RasterGrid.lonLat(7.43, 46.92, 7.50, 46.955, 14, 7)),
        )
        for ((name, source, grid) in cases) {
            val (raster, indices) = source
            for (resampling in Resampling.entries) {
                val resampled = raster.resample(grid, resampling)
                assertEquals(grid.width to grid.height, resampled.width to resampled.height, name)
                assertEquals(raster.others, resampled.others)
                val got = resampled.window(indices, 0 until grid.height, 0 until grid.width)
                val want = cells(expected.getValue(name).jsonObject.getValue(resampling.name))
                // Molap's LV95 and PROJ within millimetres: the values within a ten-thousandth; exactextract's shares in floats
                val tolerance = if (raster === lv95 || grid is RasterGrid.Projected || resampling == Resampling.AVERAGE) 1e-4 else 1e-9
                val wrong = want.indices.filter { k ->
                    val w = want[k]
                    val g = got[k]
                    if (w.isNaN()) !g.isNaN() else g.isNaN() || abs(g - w) > tolerance * maxOf(1.0, abs(w))
                }
                assertTrue(wrong.isEmpty(), "$name, $resampling: ${wrong.size} of ${want.size} cells differ, as ${wrong.take(4).map { "cell $it: ${got[it]}, oracle ${want[it]}" }}")
                assertTrue(got.count { !it.isNaN() } > want.size / 3, "$name, $resampling: values")
            }
        }
    }

    /**
     * The global store (arrays of time, longitude, latitude over 0..360, from the south) taken onto the grid of the
     * climate store and the other way: the result read by windows as the raster on that grid is, its time kept; combined
     * with that raster, the input on the other grid taken onto it.
     */
    @Test
    fun ontoTheGridOfAnother() = runBlocking {
        val climate = climate()
        val dataset = ZarrDataset.open(FileZarrStore(File(javaClass.getResource("/zarr/global_v2.zarr")!!.toURI()).toPath()))
        val global = Raster.of(dataset, dataset["value"]!!)!!
        val grid = climate.grid as RasterGrid.LonLat
        val onClimate = global.resample(grid, Resampling.BILINEAR)
        assertEquals(listOf("time"), onClimate.others)
        assertEquals(grid.width to grid.height, onClimate.width to onClimate.height)
        // Each cell the bilinear value of the global store at its center
        val lons = DoubleArray(grid.width * grid.height) { grid.longitudes[it % grid.width] }
        val lats = DoubleArray(grid.width * grid.height) { grid.latitudes[it / grid.width] }
        val at = global.valuesAt(lons, lats, mapOf("time" to 1), Interpolation.BILINEAR)
        val slice = onClimate.slice(mapOf("time" to 1))
        for (k in at.indices) assertEquals(at[k].toFloat(), slice.values[k], 1e-4f, "Cell $k")
        // A window of it as a window of the global store's grid laid out: rows from the south, 0..360
        val onGlobal = climate.resample(global.grid, Resampling.NEAREST)
        assertTrue(onGlobal.grid.rowIndex.contentEquals(global.grid.rowIndex) && onGlobal.grid.columnIndex.contentEquals(global.grid.columnIndex), "Laid out as the global store")
        val whole = onGlobal.slice(mapOf("time" to 2))
        val window = onGlobal.window(mapOf("time" to 2), 15..20, 70..80)
        for (r in 15..20) for (c in 70..80) {
            val w = window[(r - 15) * 11 + c - 70]
            val s = whole[r, c].toDouble()
            assertTrue(w.toFloat() == s.toFloat() || (w.isNaN() && s.isNaN()), "Window at $r, $c: $w, slice $s")
        }
        assertTrue(whole.values.count { !it.isNaN() } in 1..60, "The climate store is a small part of the world")
        // Combined: the global store taken onto the climate store's grid
        // (at its second time: its times are not those of the climate store)
        val sum = combine(listOf(RasterInput(climate), RasterInput(global, mapOf("time" to 1), Resampling.BILINEAR)), "sum") { (t, g) -> t + g }
        assertEquals(climate.grid.width to climate.grid.height, sum.width to sum.height)
        val t2m = climate.slice(mapOf("time" to 1)).values
        val combined = sum.slice(mapOf("time" to 1)).values
        for (k in t2m.indices) {
            val want = t2m[k] + at[k]
            assertTrue(abs(combined[k] - want) < 1e-3 || (combined[k].isNaN() && want.isNaN()), "Combined cell $k: ${combined[k]}, $want")
        }
    }
}
