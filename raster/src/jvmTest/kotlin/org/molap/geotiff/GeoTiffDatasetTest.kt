/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geotiff

import org.molap.array.ArrayDataset
import org.molap.array.ArraySlice
import org.molap.io.ByteArraySource
import org.molap.io.HttpSource
import org.molap.raster.Raster
import org.molap.raster.RasterGrid
import org.molap.raster.toLonLat
import org.molap.tiff.TiffReader
import org.molap.tiff.UnsupportedTiffException
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetSocketAddress
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The GeoTIFF files written by GDAL (src/jvmTest/resources/geotiff, by its generate.py) read as datasets and rasters:
 * their values (computable from the band, row and column), their coordinates and coordinate systems compared with what
 * GDAL and PROJ say of them (expected.json), their overviews, and a COG read by ranges from a web server.
 */
class GeoTiffDatasetTest {
    private fun bytes(name: String): ByteArray = javaClass.getResource("/geotiff/$name")!!.readBytes()

    private fun open(name: String): GeoTiffDataset = runBlocking { GeoTiffDataset.open(ByteArraySource(bytes(name)), name) }

    private val expected: JsonObject = Json.parseToJsonElement(String(bytes("expected.json"))).jsonObject

    private fun expectedCell(file: String, cell: String): DoubleArray =
        expected.getValue(file).jsonObject.getValue("cells").jsonObject.getValue(cell).jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()

    @Test
    fun projectedBands() = runBlocking {
        val dataset = open("lv95.tif")
        assertEquals(mapOf("band" to 2, "y" to 30, "x" to 40), dataset.dimensions)
        assertEquals(listOf("lv95"), dataset.dataVariables.map { it.name })
        assertEquals(listOf("band"), dataset.defaultSpread)
        assertEquals(listOf("elevation", "slope"), dataset.coordinates.getValue("band").readStrings().toList())
        assertEquals(2600050.0, dataset.coordinates.getValue("x").read()[0])
        assertEquals(1199950.0, dataset.coordinates.getValue("y").read()[0])
        assertTrue("LV95" in dataset.crs!!.name, dataset.crs.name)
        // The elevation scaled (0.5) and offset (100); NoData at the first cell of both bands
        val values = dataset["lv95"]!!.read(listOf(ArraySlice.all(2), ArraySlice(14, 16), ArraySlice(19, 22, 2)))
        assertEquals(2 * 2 * 2, values.size)
        assertEquals(0.5 * (1000 + 40 * 14 + 19) + 100, values[0])
        assertEquals(0.5 * (1000 + 40 * 15 + 21) + 100, values[3])
        assertEquals((2000 + 40 * 14 + 19).toDouble(), values[4])
        assertTrue(dataset["lv95"]!!.read(listOf(ArraySlice.all(2), ArraySlice.index(0), ArraySlice.index(0))).all { it.isNaN() })
        // Bands of different units: none for the variable
        assertNull(dataset["lv95"]!!.units)

        // A raster on a projected grid, its cells where PROJ puts them
        val raster = assertNotNull(Raster.of(dataset, dataset["lv95"]!!))
        val grid = assertIs<RasterGrid.Projected>(raster.grid)
        assertEquals(40, raster.width)
        assertEquals(30, raster.height)
        assertEquals(listOf("band"), raster.others)
        for (cell in listOf("0,0", "29,39", "15,20")) {
            val (row, column) = cell.split(',').map { it.toInt() }
            val lonLat = grid.lonLat(row, column)
            val want = expectedCell("lv95.tif", cell)
            assertTrue(abs(lonLat[0] - want[0]) < 1e-5 && abs(lonLat[1] - want[1]) < 1e-5, "$cell: ${lonLat.toList()}, PROJ ${want.toList()}")
            assertEquals(row to column, grid.cellAt(want[1], want[0]))
        }
        val slice = raster.slice(mapOf("band" to 1))
        assertEquals((2000 + 40 * 15 + 20).toDouble(), slice.valueAt(expectedCell("lv95.tif", "15,20")[1], expectedCell("lv95.tif", "15,20")[0]))
        assertTrue(slice.valueAt(46.0, 7.0).isNaN(), "Outside the grid")

        // Resampled to latitudes and longitudes for the maps: the same value at the center of a cell, none outside
        val draped = slice.toLonLat()
        assertIs<RasterGrid.LonLat>(draped.grid)
        val center = expectedCell("lv95.tif", "15,20")
        assertEquals((2000 + 40 * 15 + 20).toDouble(), draped.valueAt(center[1], center[0]))
        assertTrue(draped.values.any { it.isNaN() } || draped.bounds[0] < slice.bounds[0] + 1e-9, "The corners of the bounding box beyond the projected grid")
        val cells = draped.values.count { !it.isNaN() }
        assertTrue(cells in 900..1500, "About the 1200 cells of the grid: $cells")
    }

    @Test
    fun bandsAsColumns() = runBlocking {
        val dataset = open("lv95.tif")
        val frame = dataset.toDataFrame(spread = dataset.defaultSpread)
        assertEquals(listOf("y", "x", "lv95 elevation", "lv95 slope"), frame.columns().toList())
        assertEquals(30 * 40, frame.rowCount)
        assertEquals(30L * 40, dataset.rowCount(listOf("lv95"), spread = listOf("band")))
        val row = 15 * 40 + 20
        assertEquals(1198450.0, frame.getValueAt(row, "y"))
        assertEquals(2602050.0, frame.getValueAt(row, "x"))
        assertEquals(0.5 * (1000 + 40 * 15 + 20) + 100, frame.getValueAt(row, "lv95 elevation"))
        assertEquals((2000 + 40 * 15 + 20).toDouble(), frame.getValueAt(row, "lv95 slope"))
        assertNull(frame.getValueAt(0, "lv95 elevation"), "NoData: no value")
        // Without spreading: a row per band and cell
        assertEquals(2 * 30 * 40, dataset.toDataFrame().rowCount)
    }

    @Test
    fun overviewsOfACloudOptimizedGeoTiff() = runBlocking {
        val dataset = open("wgs84_cog.tif")
        assertNull(dataset.crs, "Longitudes and latitudes")
        val raster = assertNotNull(Raster.of(dataset, dataset.dataVariables.single()))
        val grid = assertIs<RasterGrid.LonLat>(raster.grid)
        assertEquals(-179.5, grid.longitudes.first())
        assertEquals(89.5, grid.latitudes.first())
        assertTrue(raster.isGlobal)
        val sizes = expected.getValue("wgs84_cog.tif").jsonObject.getValue("overviews").jsonArray.map { size -> size.jsonArray.map { it.jsonPrimitive.int } }
        assertEquals(sizes, raster.levels.map { listOf(it.width, it.height) })
        // At most 20,000 cells: the first overview, whose cells are those GDAL picks (nearest)
        val slice = raster.sliceWithin(maxCells = 20_000)
        assertEquals(180 to 90, slice.width to slice.height)
        val overview = expected.getValue("wgs84_cog.tif").jsonObject.getValue("overview0").jsonArray.map { it.jsonPrimitive.double }
        assertEquals(overview, listOf(slice[0, 0].toDouble(), slice[45, 90].toDouble(), slice[89, 179].toDouble()))
        // A value at a place: the cell of the overview holding it
        assertEquals((360 * 90 + 180).toDouble(), slice.valueAt(-0.5, 0.5))
        // Whole when it fits
        assertEquals(360 to 180, raster.sliceWithin(maxCells = 100_000).let { it.width to it.height })
    }

    /**
     * The overviews of a COG whose band is scaled (GDAL writes the scale, offset, unit and description in the metadata of
     * the full image only): decoded as the full image, as GDAL decodes them.
     */
    @Test
    fun scaledOverviews() = runBlocking {
        val dataset = open("scaled_cog.tif")
        val raster = assertNotNull(Raster.of(dataset, dataset.dataVariables.single()))
        val want = expected.getValue("scaled_cog.tif").jsonObject
        assertEquals(want.getValue("overviews").jsonArray.map { size -> size.jsonArray.map { it.jsonPrimitive.int } }, raster.levels.map { listOf(it.width, it.height) })
        // The full image: 0.5 + 0.0001 (1000 + 10 row + column)
        val whole = raster.slice()
        assertEquals(0.5 + 0.0001 * (1000 + 10 * 3 + 7), whole[3, 7].toDouble(), 1e-6)
        assertEquals("1", raster.variable.units)
        // Its first overview: decoded alike, with its unit
        val level = raster.levels.first()
        assertEquals("1", level.variable.units)
        val overview = level.slice()
        for ((cell, value) in want.getValue("overview0").jsonObject) {
            val (r, c) = cell.split(',').map { it.toInt() }
            assertEquals(value.jsonPrimitive.double, overview[r, c].toDouble(), 1e-6, "Overview cell $cell")
        }
        // Read from the overview when too large: within the range of the full image
        val coarse = raster.sliceWithin(maxCells = 10_000)
        assertTrue(coarse.width < whole.width)
        assertTrue(coarse.min >= whole.min - 1e-6 && coarse.max <= whole.max + 1e-6, "${coarse.min}..${coarse.max}, ${whole.min}..${whole.max}")
    }

    @Test
    fun readByRangesFromAWebServer() {
        val bytes = bytes("wgs84_cog.tif")
        var ranges = 0
        var sent = 0L
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            when {
                exchange.requestMethod == "HEAD" -> {
                    exchange.responseHeaders.add("Content-Length", bytes.size.toString())
                    exchange.sendResponseHeaders(200, -1)
                }
                range != null -> {
                    ranges++
                    val (from, to) = range.removePrefix("bytes=").split('-').map { it.toInt() }
                    val part = bytes.copyOfRange(from, minOf(bytes.size, to + 1))
                    sent += part.size
                    exchange.responseHeaders.add("Content-Range", "bytes $from-${from + part.size - 1}/${bytes.size}")
                    exchange.sendResponseHeaders(206, part.size.toLong())
                    exchange.responseBody.write(part)
                }
                else -> {
                    sent += bytes.size
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.write(bytes)
                }
            }
            exchange.close()
        }
        server.start()
        try {
            runBlocking {
                val source = HttpSource.open("http://127.0.0.1:${server.address.port}/world.tif")
                ranges = 0
                sent = 0
                val dataset = GeoTiffDataset.open(source, "world.tif")
                val raster = Raster.of(dataset, dataset.dataVariables.single())!!
                val slice = raster.sliceWithin(maxCells = 20_000)
                assertEquals((360 * 90 + 180).toDouble(), slice[45, 90].toDouble())
                // Its beginning at once (64 KB: its directories), then the tiles of the overview only, not those of the image
                assertTrue(ranges <= 4, "$ranges ranges")
                assertTrue(sent - TiffReader.HEADER_BYTES < bytes.size / 4, "$sent of ${bytes.size} bytes")
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun pixelIsPoint() = runBlocking {
        val dataset = open("point_utm.tif")
        assertEquals(500000.0, dataset.coordinates.getValue("x").read()[0])
        assertEquals(5200000.0, dataset.coordinates.getValue("y").read()[0])
        val raster = assertNotNull(Raster.of(dataset, dataset.dataVariables.single()))
        val lonLat = raster.grid.lonLat(0, 0)
        val want = expectedCell("point_utm.tif", "0,0")
        assertTrue(abs(lonLat[0] - want[0]) < 1e-5 && abs(lonLat[1] - want[1]) < 1e-5, "${lonLat.toList()}, PROJ ${want.toList()}")
        assertEquals(23.0, raster.slice()[2, 3].toDouble())
    }

    /**
     * The internal mask of GDAL (an image of 1 bit for the full image, one for each overview): its cells of 0 without
     * value, as rasterio reads them (read(masked=True)), in the full image and in each overview; the values stored under
     * it (1000 + 10 row + column everywhere) not shown.
     */
    @Test
    fun internalMaskIsNoValue() = runBlocking {
        val dataset = open("masked_cog.tif")
        val levels = expected.getValue("masked_cog.tif").jsonObject.getValue("levels").jsonArray.map { it.jsonObject }
        val datasets = listOf<ArrayDataset>(dataset) + dataset.levels
        assertEquals(levels.size, datasets.size, "The full image and its overviews")
        for ((k, level) in levels.withIndex()) {
            val (width, height) = level.getValue("size").jsonArray.map { it.jsonPrimitive.int }
            val variable = datasets[k].dataVariables.single()
            assertContentEquals(intArrayOf(height, width), variable.shape)
            val values = variable.read()
            val masked = level.getValue("masked").jsonArray.map { row -> row.jsonArray.map { run -> run.jsonArray.map { it.jsonPrimitive.int } } }
            for (r in 0 until height) {
                val runs = masked[r]
                for (c in 0 until width) {
                    val none = runs.any { (from, to) -> c in from until to }
                    assertEquals(none, values[r * width + c].isNaN(), "Level $k, row $r, column $c")
                }
            }
            assertTrue(masked.any { it.isNotEmpty() }, "Level $k has cells masked")
        }
        // The full image: what is not masked as stored
        val whole = dataset.dataVariables.single().read()
        assertEquals(1000.0 + 10 * 3 + 7, whole[3 * 256 + 7])
        // The first overview: its values where not masked, as rasterio reads them
        val overview = dataset.levels.first().dataVariables.single().read()
        for ((cell, value) in levels[1].getValue("values").jsonObject) {
            val (r, c) = cell.split(',').map { it.toInt() }
            assertEquals(value.jsonPrimitive.double, overview[r * 128 + c], "Overview cell $cell")
        }
        // A window across tiles, from within the disc: its mask read at the same place
        val window = dataset.dataVariables.single().read(listOf(ArraySlice(40, 90), ArraySlice(60, 150)))
        val masked = levels[0].getValue("masked").jsonArray
        for (r in 0 until 50) for (c in 0 until 90) {
            val none = masked[40 + r].jsonArray.any { run -> (60 + c) in run.jsonArray[0].jsonPrimitive.int until run.jsonArray[1].jsonPrimitive.int }
            assertEquals(none, window[r * 90 + c].isNaN(), "Window row ${40 + r}, column ${60 + c}")
            if (!none) assertEquals(1000.0 + 10 * (40 + r) + 60 + c, window[r * 90 + c])
        }
    }

    @Test
    fun alphaIsNoValue() = runBlocking {
        val dataset = open("alpha.tif")
        assertEquals(mapOf("latitude" to 4, "longitude" to 6), dataset.dimensions, "The alpha is no band")
        val values = dataset.dataVariables.single().read()
        assertTrue(values[0].isNaN())
        assertEquals(12.0, values[1 * 6 + 2])
    }

    @Test
    fun rotatedIsDataNotARaster() = runBlocking {
        val dataset = open("rotated.tif")
        assertNull(Raster.of(dataset, dataset.dataVariables.single()), "Not rectilinear")
        val frame = dataset.toDataFrame()
        assertEquals(listOf("y", "x", "rotated"), frame.columns().toList())
        assertEquals(12.0, frame.getValueAt(2 * 5 + 2, "rotated"))
        assertContentEquals(intArrayOf(5, 5), dataset.dataVariables.single().shape)
    }

    @Test
    fun picturesAndClassesRefused() {
        assertFailsWith<UnsupportedTiffException> { open("rgb.tif") }.also { assertTrue("RGB" in it.message!!) }
        assertFailsWith<UnsupportedTiffException> { open("palette.tif") }.also { assertTrue("color table" in it.message!!) }
    }
}
