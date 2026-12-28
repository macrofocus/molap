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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A raster read at a coarser resolution: its blocks of cells averaged rather than every n-th cell
 * read. As xarray's coarsen (resources/aggregate, generate.py), a checkerboard without aliasing, a global grid of 0..360
 * aggregated as the map shows it.
 */
class AggregateTest {
    private fun dataset(path: String) = runBlocking { ZarrDataset.open(FileZarrStore(File(javaClass.getResource(path)!!.toURI()).toPath())) }

    private fun close(got: Double, want: Double, tolerance: Double) = if (want.isNaN()) got.isNaN() else abs(got - want) <= tolerance * maxOf(1.0, abs(want))

    /** Blocks of 4 and 5 (cells over at the south and east edges, a block without values) as xarray's coarsen. */
    @Test
    fun asXarray() = runBlocking {
        val dataset = dataset("/aggregate/grid_v2.zarr")
        val raster = Raster.of(dataset, dataset["value"]!!)!!
        val expected: JsonObject = Json.parseToJsonElement(javaClass.getResource("/aggregate/expected.json")!!.readText()).jsonObject
        val statistics = mapOf("mean" to ZonalStatistic.MEAN, "sum" to ZonalStatistic.SUM, "min" to ZonalStatistic.MIN, "max" to ZonalStatistic.MAX, "count" to ZonalStatistic.COUNT)
        // Read in windows of the chunks (10 x 16), and of a block each when few values may be read at once
        for (limit in listOf(8_000_000L, 40L)) for (factor in listOf(4, 5)) {
            overValues = limit
            val entry = expected.getValue("$factor").jsonObject
            for ((name, statistic) in statistics) {
                val slice = raster.aggregate(mapOf("time" to 1), factor, statistic)
                val want = entry.getValue(name).jsonArray.map { row -> row.jsonArray.map { if (it is JsonNull) Double.NaN else it.jsonPrimitive.double } }
                assertEquals(want.size to want.first().size, slice.height to slice.width, "$factor, $name")
                for (r in want.indices) for (c in want[r].indices) {
                    // The slices keep floats of 32 bits
                    assertTrue(close(slice[r, c].toDouble(), want[r][c], 1e-6), "$factor, $name at $r, $c: ${slice[r, c]}, xarray ${want[r][c]}")
                }
                val grid = slice.grid as RasterGrid.LonLat
                val latitudes = entry.getValue("latitudes").jsonArray.map { it.jsonPrimitive.double }
                val longitudes = entry.getValue("longitudes").jsonArray.map { it.jsonPrimitive.double }
                for ((i, latitude) in latitudes.withIndex()) assertTrue(abs(grid.latitudes[i] - latitude) < 1e-9, "$factor: latitude $i")
                for ((i, longitude) in longitudes.withIndex()) assertTrue(abs(grid.longitudes[i] - longitude) < 1e-9, "$factor: longitude $i")
            }
        }
    }

    @kotlin.test.AfterTest
    fun reset() {
        overValues = 8_000_000L
    }

    /** A checkerboard: every other cell is of one color, its blocks of 2 x 2 the mean of both. */
    @Test
    fun checkerboardDoesNotAlias() = runBlocking {
        val rows = 64
        val columns = 96
        fun json(text: String) = text.encodeToByteArray()
        fun doubles(values: List<Double>) = ByteBuffer.allocate(8 * values.size).order(ByteOrder.LITTLE_ENDIAN).also { b -> values.forEach { b.putDouble(it) } }.array()
        val store = MemoryZarrStore(mapOf(
            ".zgroup" to json("""{"zarr_format": 2}"""),
            "lon/.zarray" to json("""{"shape": [$columns], "chunks": [$columns], "dtype": "<f8", "fill_value": null, "order": "C", "filters": null, "compressor": null, "zarr_format": 2}"""),
            "lon/.zattrs" to json("""{"_ARRAY_DIMENSIONS": ["lon"], "units": "degrees_east"}"""),
            "lon/0" to doubles((0 until columns).map { -12.0 + 0.25 * it }),
            "lat/.zarray" to json("""{"shape": [$rows], "chunks": [$rows], "dtype": "<f8", "fill_value": null, "order": "C", "filters": null, "compressor": null, "zarr_format": 2}"""),
            "lat/.zattrs" to json("""{"_ARRAY_DIMENSIONS": ["lat"], "units": "degrees_north"}"""),
            "lat/0" to doubles((0 until rows).map { 60.0 - 0.25 * it }),
            "v/.zarray" to json("""{"shape": [$rows, $columns], "chunks": [32, 48], "dtype": "<f8", "fill_value": null, "order": "C", "filters": null, "compressor": null, "zarr_format": 2}"""),
            "v/.zattrs" to json("""{"_ARRAY_DIMENSIONS": ["lat", "lon"]}"""),
        ) + (0 until 2).flatMap { cr -> (0 until 2).map { cc -> "v/$cr.$cc" to doubles((0 until 32 * 48).map { i -> ((cr * 32 + i / 48 + cc * 48 + i % 48) % 2).toDouble() }) } })
        val dataset = ZarrDataset.open(store)
        val raster = Raster.of(dataset, dataset["v"]!!)!!
        // Every other cell, as before: of one color
        val strided = raster.slice(stride = 2)
        assertTrue(strided.values.all { it == strided.values.first() }, "Every other cell aliases")
        // A quarter of the cells: the blocks of 2 x 2, all the mean of both colors
        val shown = raster.sliceWithin(maxCells = rows * columns / 4)
        assertEquals(columns / 2 to rows / 2, shown.width to shown.height)
        assertTrue(shown.values.all { it == 0.5f }, "Blocks of 2 x 2: ${shown.values.toSet()}")
        assertEquals(0.5 to 0.5, shown.min to shown.max)
        // Over the same place as the cells: blocks of whole cells, their bounds those of the grid
        val bounds = raster.bounds
        for (i in 0 until 4) assertTrue(abs(shown.bounds[i] - bounds[i]) < 1e-9, "Bound $i: ${shown.bounds[i]}, ${bounds[i]}")
    }

    /**
     * A global grid of 0..360 from the south (global_v2), turned to -180..180 and from the north as the map shows it:
     * its blocks those of the grid shown, read in bands of rows, the same as from the whole slice.
     */
    @Test
    fun globalGridAsShown() = runBlocking {
        val dataset = dataset("/zarr/global_v2.zarr")
        val raster = Raster.of(dataset, dataset["value"]!!)!!
        val whole = raster.slice(mapOf("time" to 1))
        for (factor in listOf(3, 4, 7)) {
            val slice = raster.aggregate(mapOf("time" to 1), factor)
            assertEquals((whole.width + factor - 1) / factor to (whole.height + factor - 1) / factor, slice.width to slice.height)
            for (r in 0 until slice.height) for (c in 0 until slice.width) {
                var sum = 0.0
                var count = 0
                for (y in r * factor until minOf(whole.height, (r + 1) * factor)) for (x in c * factor until minOf(whole.width, (c + 1) * factor)) {
                    val v = whole[y, x].toDouble()
                    if (!v.isNaN()) { sum += v; count++ }
                }
                assertTrue(close(slice[r, c].toDouble(), sum / count, 1e-6), "$factor at $r, $c")
            }
            val grid = slice.grid as RasterGrid.LonLat
            assertTrue(grid.longitudes.toList().zipWithNext().all { (a, b) -> a < b } && grid.longitudes.first() >= -180.0, "Longitudes from the west")
            assertTrue(grid.latitudes.toList().zipWithNext().all { (a, b) -> a > b }, "Latitudes from the north")
        }
        // Too large to show whole: aggregated
        val shown = raster.sliceWithin(mapOf("time" to 1), maxCells = 1_000)
        assertTrue(shown.width * shown.height <= 1_200 && shown.width < whole.width, "${shown.width} x ${shown.height}")
    }

    @Test
    fun onlyAggregations() = runBlocking {
        val dataset = dataset("/aggregate/grid_v2.zarr")
        val raster = Raster.of(dataset, dataset["value"]!!)!!
        val refused = runCatching { raster.aggregate(factor = 2, statistic = ZonalStatistic.STDEV) }.exceptionOrNull()
        assertTrue(refused is IllegalArgumentException, "$refused")
        // A factor of 1: the slice itself
        val one = raster.aggregate(mapOf("time" to 1), 1)
        val slice = raster.slice(mapOf("time" to 1))
        assertEquals(slice.width to slice.height, one.width to one.height)
        for (i in slice.values.indices) assertTrue(slice.values[i] == one.values[i] || (slice.values[i].isNaN() && one.values[i].isNaN()), "Cell $i")
    }
}
