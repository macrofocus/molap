/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(kotlin.time.ExperimentalTime::class)

package org.molap.netcdf

import org.molap.raster.Raster
import org.molap.raster.RasterGrid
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
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * NetCDF files read as xarray reads them (resources/netcdf, generate.py: written by xarray, its decoding in
 * expected.json): the climate store as NetCDF 4 (deflated chunks, int16 scaled with a fill value) and NetCDF 3, its
 * values, times and coordinates as xarray decodes them and as the Zarr store has them, a raster on its grid; a group;
 * texts of NetCDF 4 and characters of NetCDF 3; a projected grid by its grid_mapping; unsigned integers and their fill
 * values; a calendar without leap days.
 */
class NetcdfDatasetTest {
    private val expected: JsonObject = Json.parseToJsonElement(javaClass.getResource("/netcdf/expected.json")!!.readText()).jsonObject

    private fun path(name: String) = File(javaClass.getResource("/netcdf/$name")!!.toURI()).path

    private fun numbers(file: String, variable: String) =
        expected.getValue(file).jsonObject.getValue(variable).jsonArray.map { if (it is JsonNull) Double.NaN else it.jsonPrimitive.double }

    private fun same(got: Double, want: Double, what: String) =
        assertTrue(if (want.isNaN()) got.isNaN() else abs(got - want) <= 1e-6 * maxOf(1.0, abs(want)), "$what: $got, xarray $want")

    @Test
    fun theClimateStoreAsXarrayReadsIt() = runBlocking {
        val zarr = ZarrDataset.open(FileZarrStore(File(javaClass.getResource("/zarr/climate_v3.zarr")!!.toURI()).toPath()))
        for (file in listOf("climate_nc4.nc", "climate_nc3.nc")) {
            val dataset = assertNotNull(NetcdfDataset.open(path(file))[""], file)
            assertEquals(listOf("time", "lat", "lon"), dataset.dimensions.keys.toList(), file)
            assertEquals(setOf("time", "lat", "lon"), dataset.coordinates.keys, file)
            assertEquals(setOf("t2m", "tp"), dataset.dataVariables.map { it.name }.toSet(), file)
            for (variable in listOf("t2m", "tp", "lat", "lon")) {
                val got = dataset[variable]!!.read(null)
                val want = numbers(file, variable)
                assertEquals(want.size, got.size, "$file $variable")
                for (i in want.indices) same(got[i], want[i], "$file $variable $i")
            }
            assertTrue(dataset["t2m"]!!.read(null)[0].isNaN(), "$file: the value missing (its _FillValue)")
            val times = dataset["time"]!!.readTimes(null).map { it.toString().removeSuffix("Z").take(19) }
            // (pandas writes the dates with a space)
            assertEquals(expected.getValue(file).jsonObject.getValue("time").jsonArray.map { it.jsonPrimitive.content.replace(' ', 'T') }, times, file)
            assertEquals("degC", dataset["t2m"]!!.units)
            assertTrue(dataset["time"]!!.isTime)
            // A window, every other cell
            val window = dataset["t2m"]!!.read(listOf(org.molap.array.ArraySlice(1, 4), org.molap.array.ArraySlice(2, 9, 2), org.molap.array.ArraySlice(0, 21, 5)))
            val whole = dataset["t2m"]!!.read(null)
            var k = 0
            for (t in 1 until 4) for (y in 2 until 9 step 2) for (x in 0 until 21 step 5) same(window[k++], whole[t * 11 * 21 + y * 21 + x], "$file window")
            // A raster as the Zarr store's
            val raster = assertNotNull(Raster.of(dataset, dataset["t2m"]!!))
            val zarrRaster = assertNotNull(Raster.of(zarr, zarr["t2m"]!!))
            assertTrue(raster.grid is RasterGrid.LonLat)
            assertEquals(zarrRaster.width to zarrRaster.height, raster.width to raster.height)
            for (time in 0 until 6) {
                val a = raster.slice(mapOf("time" to time)).values
                val b = zarrRaster.slice(mapOf("time" to time)).values
                for (i in a.indices) assertTrue(a[i] == b[i] || (a[i].isNaN() && b[i].isNaN()), "$file time $time cell $i: ${a[i]}, Zarr ${b[i]}")
            }
            // As data: a row per cell and time
            assertEquals(zarr.toDataFrame().rowCount, dataset.toDataFrame().rowCount)
        }
    }

    @Test
    fun aGroup() {
        val datasets = NetcdfDataset.open(path("groups.nc"))
        assertEquals(setOf("", "era5"), datasets.keys)
        assertEquals("Groups", datasets.getValue("").title)
        val era5 = datasets.getValue("era5")
        assertEquals(setOf("t2m", "tp"), era5.dataVariables.map { it.name }.toSet())
        assertEquals(listOf("t2m", "tp"), Raster.variables(era5).map { it.name })
        assertTrue(Raster.variables(datasets.getValue("")).isEmpty())
    }

    @Test
    fun texts() = runBlocking {
        for (file in listOf("texts.nc", "texts_nc3.nc")) {
            val dataset = NetcdfDataset.open(path(file)).getValue("")
            val name = dataset["name"]!!
            assertTrue(name.isString, file)
            assertEquals(listOf("station"), name.dimensions, file)
            assertEquals(expected.getValue(file).jsonObject.getValue("name").jsonArray.map { it.jsonPrimitive.content }, name.readStrings(null).toList(), file)
            assertEquals(3, dataset.toDataFrame().rowCount)
        }
    }

    @Test
    fun aProjectedGrid() = runBlocking {
        val dataset = NetcdfDataset.open(path("lv95.nc")).getValue("")
        val crs = assertNotNull(dataset.crs, "The coordinate system of the grid_mapping")
        val raster = assertNotNull(Raster.of(dataset, dataset["value"]!!))
        val grid = raster.grid as RasterGrid.Projected
        assertEquals(12 to 10, grid.width to grid.height)
        // Bern, about: 7.44 E, 46.95 N at 2,600,500 E, 1,199,500 N
        val p = crs.toWgs84(2_600_500.0, 1_199_500.0)
        assertTrue(abs(p[0] - 7.44) < 0.02 && abs(p[1] - 46.95) < 0.02, "${p.toList()}")
        val values = raster.slice().values
        val want = numbers("lv95.nc", "value")
        for (i in want.indices) same(values[i].toDouble(), want[i], "Cell $i")
    }

    /**
     * Unsigned integers as xarray decodes them: a NetCDF 4 ushort whose _FillValue is 65535 (NetCDF-Java gives it as -1),
     * scaled; a NetCDF 3 byte marked _Unsigned (128 to 255 stored as negative bytes), its _FillValue -1 being 255.
     */
    @Test
    fun unsignedIntegers() = runBlocking {
        for ((file, variable) in listOf("unsigned.nc" to "u", "unsigned_nc3.nc" to "b")) {
            val got = NetcdfDataset.open(path(file)).getValue("")[variable]!!.read(null)
            val want = numbers(file, variable)
            assertEquals(want.size, got.size, file)
            for (i in want.indices) same(got[i], want[i], "$file $i")
        }
    }

    @Test
    fun aCalendarWithoutLeapDays() = runBlocking {
        val dataset = NetcdfDataset.open(path("noleap.nc")).getValue("")
        val times = dataset["time"]!!.readTimes(null).map { it.toString().removeSuffix("Z").take(19) }
        assertEquals(expected.getValue("noleap.nc").jsonObject.getValue("time").jsonArray.map { it.jsonPrimitive.content }, times)
    }
}
