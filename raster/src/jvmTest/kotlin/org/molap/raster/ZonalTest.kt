/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import org.molap.geotiff.GeoTiffDataset
import org.molap.io.ByteArraySource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.macrofocus.kts.io.WKTReader
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The statistics of rasters within polygons, compared with those of exactextract (src/jvmTest/resources/zonal, by its
 * generate.py): a geographic raster (the cells weighted by their spherical area too) and a projected one (Swiss LV95),
 * polygons on the edges of cells, with a hole, of several parts, inside a single cell, across the edge of the raster,
 * concave; along lines, compared with shapely's clipping; and the values of a raster at points, nearest and bilinear.
 */
class ZonalTest {
    private fun bytes(path: String): ByteArray = javaClass.getResource(path)!!.readBytes()

    private fun raster(path: String): Raster = runBlocking {
        val dataset = GeoTiffDataset.open(ByteArraySource(bytes(path)), path.substringAfterLast('/'))
        Raster.of(dataset, dataset.dataVariables.single())!!
    }

    private val expected: JsonObject = Json.parseToJsonElement(String(bytes("/zonal/expected.json"))).jsonObject

    private val names = mapOf(
        "count" to ZonalStatistic.COUNT, "area" to ZonalStatistic.AREA, "sum" to ZonalStatistic.SUM, "mean" to ZonalStatistic.MEAN,
        "min" to ZonalStatistic.MIN, "max" to ZonalStatistic.MAX, "stdev" to ZonalStatistic.STDEV,
    )

    /** Compares the statistics of [raster] (at [indices]) within the polygons of [file] in expected.json with exactextract's. */
    private fun compare(file: String, raster: Raster, indices: Map<String, Int>, tolerance: Double) = runBlocking {
        val entry = expected.getValue(file).jsonObject
        val polygons = entry.getValue("polygons").jsonObject.mapValues { WKTReader().read(it.value.jsonPrimitive.content) }
        val ours = raster.zonal(polygons.values.toList(), indices = indices)
        for ((k, name) in polygons.keys.withIndex()) {
            val theirs = entry.getValue("statistics").jsonObject.getValue(name).jsonObject
            for ((key, statistic) in names) {
                val want = theirs.getValue(key).let { if (it is JsonNull) Double.NaN else it.jsonPrimitive.double }
                val got = ours.getValue(statistic)[k]
                val close = if (want.isNaN()) got.isNaN() else abs(got - want) <= tolerance * maxOf(1.0, abs(want))
                assertTrue(close, "$file, $name, $key: $got, exactextract $want")
            }
        }
    }

    /**
     * Within 1e-7: exactextract keeps the coverage fractions and the areas of the cells in floats of 32 bits (214.3296
     * cells here are 214.3296007514 there); how exact ours are, [exactCoverage] checks.
     */
    @Test
    fun geographicAsExactextract() {
        compare("europe.tif", raster("/zonal/europe.tif"), emptyMap(), 1e-7)
    }

    @Test
    fun projectedAsExactextract() {
        // The vertices projected by molap's coordinate systems rather than PROJ's: within a few millimeters
        compare("lv95.tif", raster("/geotiff/lv95.tif"), mapOf("band" to 0), 1e-6)
    }

    @Test
    fun exactCoverage() {
        val raster = raster("/zonal/europe.tif")
        // A square on the edges of cells: 16 whole cells
        val square = raster.grid.coverage(WKTReader().read("POLYGON ((5 48, 6 48, 6 49, 5 49, 5 48))"))
        assertEquals(16, square.size)
        assertTrue(square.fractions.all { it == 1.0 })
        // The area of a polygon inside the grid: the sum of the areas of the cells (in degrees) times their fractions
        for (wkt in listOf("POLYGON ((4.3 46.1, 8.9 46.7, 6.1 49.6, 4.3 46.1))", "POLYGON ((8 44, 12 44, 12 48, 10.1 45.3, 8 48, 8 44))",
            "POLYGON ((7.03 47.03, 7.21 47.03, 7.12 47.2, 7.03 47.03))")) {
            val polygon = WKTReader().read(wkt)
            val coverage = raster.grid.coverage(polygon)
            val area = coverage.fractions.sum() * 0.25 * 0.25
            assertTrue(abs(area - polygon.area) < 1e-12, "$wkt: $area, ${polygon.area}")
        }
        // Outside the grid, or a point: no cells
        assertEquals(0, raster.grid.coverage(WKTReader().read("POLYGON ((30 10, 31 10, 31 11, 30 10))")).size)
        assertEquals(0, raster.grid.coverage(WKTReader().read("POINT (6 48)")).size)
    }

    /**
     * Along lines (resources/zonal/lines.py, by shapely: each line clipped to each cell, its length there along great
     * circles on a geographic grid, plain on LV95): the cells crossed, the length over them, the sum of their values,
     * their mean and deviation weighted by the length in each, their extremes; diagonal, along a row and a column,
     * through the cell without a value, inside a cell, back into a cell, across the edge, of several parts, outside.
     */
    @Test
    fun alongLinesAsShapely() = runBlocking {
        val lines: JsonObject = Json.parseToJsonElement(String(bytes("/zonal/lines.json"))).jsonObject
        for ((file, raster, indices, tolerance) in listOf(
            Quad("europe.tif", raster("/zonal/europe.tif"), emptyMap(), 1e-9),
            // The vertices projected by molap's coordinate systems rather than PROJ's: within a few millimeters
            Quad("lv95.tif", raster("/geotiff/lv95.tif"), mapOf("band" to 0), 1e-5),
        )) {
            val entry = lines.getValue(file).jsonObject
            val geometries = entry.getValue("lines").jsonObject.mapValues { WKTReader().read(it.value.jsonPrimitive.content) }
            val ours = raster.zonal(geometries.values.toList(), indices = indices)
            for ((k, name) in geometries.keys.withIndex()) {
                val theirs = entry.getValue("statistics").jsonObject.getValue(name).jsonObject
                assertEquals(theirs.getValue("crossed").jsonPrimitive.double.toInt(), raster.grid.coverage(geometries.getValue(name)).size, "$file, $name: the cells crossed")
                for ((key, statistic) in names) {
                    val want = theirs.getValue(key).let { if (it is JsonNull) Double.NaN else it.jsonPrimitive.double }
                    val got = ours.getValue(statistic)[k]
                    val close = if (want.isNaN()) got.isNaN() else abs(got - want) <= tolerance * maxOf(1.0, abs(want))
                    assertTrue(close, "$file, $name, $key: $got, shapely $want")
                }
            }
        }
    }

    private data class Quad(val file: String, val raster: Raster, val indices: Map<String, Int>, val tolerance: Double)

    @Test
    fun valuesAtPoints() = runBlocking {
        val raster = raster("/geotiff/lv95.tif")
        val crs = (raster.grid as RasterGrid.Projected).crs
        // The elevation (band 0) is linear in the row and column: 0.5 (1000 + 40 row + column) + 100
        fun elevation(row: Double, column: Double) = 0.5 * (1000 + 40 * row + column) + 100
        val points = listOf(15.0 to 20.0, 15.25 to 20.4, 2.6 to 37.9, 28.4 to 1.1)
        val lonLats = points.map { (row, column) -> crs.toWgs84(2600000 + 100 * (column + 0.5), 1200000 - 100 * (row + 0.5)) }
        val longitudes = DoubleArray(points.size) { lonLats[it][0] }
        val latitudes = DoubleArray(points.size) { lonLats[it][1] }
        val bilinear = raster.valuesAt(longitudes, latitudes, mapOf("band" to 0), Interpolation.BILINEAR)
        val nearest = raster.valuesAt(longitudes, latitudes, mapOf("band" to 0))
        for ((i, point) in points.withIndex()) {
            // The points projected to WGS84 and back by molap's LV95: within a few centimeters (5e-4 of a cell)
            assertTrue(abs(bilinear[i] - elevation(point.first, point.second)) < 1e-3, "$point: ${bilinear[i]}")
            assertEquals(elevation(kotlin.math.round(point.first), kotlin.math.round(point.second)), nearest[i], "$point")
        }
        // The slope (band 1) next to the cell without a value, outside the grid
        val nodata = crs.toWgs84(2600000 + 100 * 0.9, 1200000 - 100 * 0.9)
        assertTrue(raster.valuesAt(doubleArrayOf(nodata[0]), doubleArrayOf(nodata[1]), mapOf("band" to 1), Interpolation.BILINEAR)[0].isNaN())
        assertTrue(raster.valuesAt(doubleArrayOf(7.0), doubleArrayOf(46.0))[0].isNaN())
    }
}
