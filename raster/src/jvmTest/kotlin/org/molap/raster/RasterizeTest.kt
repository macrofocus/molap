/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.macrofocus.kts.geom.Coordinate
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.GeometryFactory
import org.macrofocus.kts.geom.LinearRing
import org.macrofocus.kts.geom.Polygon
import org.molap.dataframe.reproject
import org.molap.geometry.CoordinateSystem
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Rows rasterized as the oracles of resources/rasterize (generate.py) do: random points as
 * datashader's points (and rasterio's count), lines as rasterio's rasterize with all_touched, polygons (with holes, of
 * several parts) as rasterio's rasterize by their centers and with all_touched, and by the shares of the cells they cover
 * as exactextract's coverage; the count, sum, mean, minimum and maximum of their values per cell, on a grid of longitudes
 * and latitudes and on a grid of kilometres in Swiss LV95, the geometries in longitudes and latitudes or in the
 * coordinates of the grid.
 */
class RasterizeTest {
    private val factory = GeometryFactory()
    private val geometries: JsonObject = Json.parseToJsonElement(javaClass.getResource("/rasterize/geometries.json")!!.readText()).jsonObject
    private val expected: JsonObject = Json.parseToJsonElement(javaClass.getResource("/rasterize/expected.json")!!.readText()).jsonObject

    private fun coordinates(array: JsonElement) = array.jsonArray.map { Coordinate(it.jsonArray[0].jsonPrimitive.double, it.jsonArray[1].jsonPrimitive.double) }.toTypedArray()

    private fun polygon(rings: JsonArray): Polygon {
        val all = rings.map { factory.createLinearRing(coordinates(it)) }
        return factory.createPolygon(all.first(), all.drop(1).toTypedArray<LinearRing>())
    }

    /** A geometry of GeoJSON. */
    private fun geometry(json: JsonObject): Geometry {
        val c = json.getValue("coordinates")
        return when (json.getValue("type").jsonPrimitive.content) {
            "Point" -> factory.createPoint(Coordinate(c.jsonArray[0].jsonPrimitive.double, c.jsonArray[1].jsonPrimitive.double))
            "LineString" -> factory.createLineString(coordinates(c))
            "Polygon" -> polygon(c.jsonArray)
            "MultiPolygon" -> factory.createMultiPolygon(c.jsonArray.map { polygon(it.jsonArray) }.toTypedArray())
            else -> throw IllegalArgumentException(json.toString())
        }
    }

    private fun gridOf(json: JsonObject): RasterGrid {
        fun d(key: String) = json.getValue(key).jsonPrimitive.double
        fun i(key: String) = json.getValue(key).jsonPrimitive.int
        return when (json.getValue("crs").jsonPrimitive.content) {
            "EPSG:4326" -> RasterGrid.lonLat(d("west"), d("south"), d("east"), d("north"), i("columns"), i("rows"))
            else -> RasterGrid.projected(CoordinateSystem.epsg(2056), d("west"), d("south"), d("east"), d("north"), i("columns"), i("rows"))
        }
    }

    private fun cells(json: JsonElement): DoubleArray = json.jsonArray.flatMap { row -> row.jsonArray.map { if (it is JsonNull) Double.NaN else it.jsonPrimitive.double } }.toDoubleArray()

    private fun check(got: DoubleArray, want: DoubleArray, what: String, tolerance: Double = 1e-9) {
        assertEquals(want.size, got.size, what)
        val wrong = want.indices.filter { k ->
            val w = want[k]
            val g = got[k]
            if (w.isNaN()) !g.isNaN() else g.isNaN() || abs(g - w) > tolerance * maxOf(1.0, abs(w))
        }
        assertTrue(wrong.isEmpty(), "$what: ${wrong.size} cells differ, as ${wrong.take(5).map { "cell $it: ${got[it]}, oracle ${want[it]}" }}")
    }

    @Test
    fun asTheOracles() {
        for (name in listOf("lonlat", "lv95")) {
            val entry = geometries.getValue(name).jsonObject
            val grid = gridOf(entry.getValue("grid").jsonObject)
            val drawn = entry.getValue("geometries").jsonObject
            val values = entry.getValue("values").jsonObject
            val want = expected.getValue(name).jsonObject
            fun of(kind: String) = drawn.getValue(kind).jsonArray.map { geometry(it.jsonObject) }
            fun valuesOf(kind: String) = values.getValue(kind).jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
            val cases = listOf(
                Triple("points", "points", PolygonCells.CENTERS),
                Triple("lines", "lines touched", PolygonCells.CENTERS),
                Triple("polygons", "polygons centers", PolygonCells.CENTERS),
                Triple("polygons", "polygons touched", PolygonCells.TOUCHED),
                Triple("polygons", "polygons coverage", PolygonCells.COVERAGE),
            )
            for ((kind, key, polygons) in cases) {
                val statistics = want.getValue(key).jsonObject
                for ((statistic, cells) in statistics) {
                    val got = grid.rasterize(of(kind), valuesOf(kind), ZonalStatistic.valueOf(statistic), polygons)
                    // exactextract's shares are floats of 32 bits
                    check(got, cells(cells), "$name, $key, $statistic", if (polygons == PolygonCells.COVERAGE) 1e-6 else 1e-9)
                }
            }
            // The points counted without values, as rasterio
            check(grid.rasterize(of("points")), cells(want.getValue("points rasterio count")), "$name, points, count without values")
        }
    }

    /** A point beyond a grid of -180..180 by a turn (345 degrees east) falls on it; values NaN are left out. */
    @Test
    fun aroundTheWorldAndWithoutValues() {
        val grid = RasterGrid.lonLat(-180.0, -90.0, 180.0, 90.0, 36, 18)
        val points = listOf(factory.createPoint(Coordinate(345.0, 5.0)), factory.createPoint(Coordinate(-10.0, 5.0)), factory.createPoint(Coordinate(-5.0, 5.0)), null)
        val counts = grid.rasterize(points)
        // 345 E is 15 W: in the cell of -20..-10; that of -10..0 holds -10 (the cell to the east of an edge) and -5
        val row = 8
        assertEquals(2.0, counts[row * 36 + 17])
        assertEquals(1.0, counts[row * 36 + 16])
        assertEquals(3.0, counts.sum())
        val means = grid.rasterize(points, doubleArrayOf(1.0, Double.NaN, 3.0, 4.0), ZonalStatistic.MEAN)
        assertEquals(3.0, means[row * 36 + 17], "Without the NaN")
        assertEquals(1.0, means[row * 36 + 16])
        assertTrue(means[0].isNaN(), "A cell without a point")
    }

    /** As a raster in memory: read as any (sliced, aggregated, its values at points, its coordinates). */
    @Test
    fun asARaster() = runBlocking {
        val grid = RasterGrid.lonLat(5.0, 45.0, 11.0, 48.5, 48, 28)
        val entry = geometries.getValue("lonlat").jsonObject
        val points = entry.getValue("geometries").jsonObject.getValue("points").jsonArray.map { geometry(it.jsonObject) }
        val raster = grid.rasterize(points, null, ZonalStatistic.COUNT, PolygonCells.CENTERS, "count", mapOf("units" to "1"))
        assertEquals("count", raster.variable.name)
        assertEquals(48 to 28, raster.width to raster.height)
        for (i in 0 until 4) assertTrue(abs(raster.bounds[i] - grid.bounds[i]) < 1e-9, "Bound $i")
        val slice = raster.slice()
        check(slice.values.map { it.toDouble() }.toDoubleArray(), grid.rasterize(points), "The slice")
        // The cells counted, by blocks of 4
        val blocks = raster.aggregate(factor = 4, statistic = ZonalStatistic.SUM)
        assertEquals(slice.values.sum().toDouble(), blocks.values.sum().toDouble(), 1e-9)
        val p = points.first().coordinate!!
        assertEquals(slice.valueAt(p.y, p.x), raster.valuesAt(doubleArrayOf(p.x), doubleArrayOf(p.y)).single().toFloat().toDouble(), 1e-9)
    }

    /**
     * The geometries in the coordinates of a projected grid (its crs: taken as they are), or of another object of the same
     * system (transformed), as the oracles of the same geometries in longitudes and latitudes.
     */
    @Test
    fun inTheCoordinatesOfTheGrid() {
        val entry = geometries.getValue("lv95").jsonObject
        val grid = gridOf(entry.getValue("grid").jsonObject) as RasterGrid.Projected
        val drawn = entry.getValue("geometries").jsonObject
        val values = entry.getValue("values").jsonObject
        val want = expected.getValue("lv95").jsonObject
        val wgs84 = CoordinateSystem.WGS84_DEGREES
        for ((kind, key, polygons) in listOf(
            Triple("points", "points", PolygonCells.CENTERS),
            Triple("lines", "lines touched", PolygonCells.CENTERS),
            Triple("polygons", "polygons centers", PolygonCells.CENTERS),
            Triple("polygons", "polygons touched", PolygonCells.TOUCHED),
            Triple("polygons", "polygons coverage", PolygonCells.COVERAGE),
        )) {
            val projected = drawn.getValue(kind).jsonArray.map { reproject(geometry(it.jsonObject), wgs84, grid.crs) }
            val v = values.getValue(kind).jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
            for (crs in listOf(grid.crs, CoordinateSystem.epsg(2056))) {
                val got = grid.rasterize(projected, v, ZonalStatistic.SUM, polygons, crs = crs)
                check(got, cells(want.getValue(key).jsonObject.getValue("SUM")), "lv95, $key, in ${if (crs === grid.crs) "its" else "another"} crs", if (polygons == PolygonCells.COVERAGE) 1e-6 else 1e-9)
            }
        }
    }

    /**
     * A map of the world in Equal Earth (EPSG:8857): a polygon along the antimeridian, given in longitudes and latitudes
     * (-180 to -170, about 10 columns of 96 km) or in the coordinates of the grid (its western edge), counts in the western
     * cells only, not across the whole map (as when -180 was projected onto the eastern edge).
     */
    @Test
    fun antimeridianOfAWorldMap() {
        val crs = CoordinateSystem.epsg(8857)
        val east = 17243959.062217
        val north = 8392927.598466
        val grid = RasterGrid.projected(crs, -east, -north, east, north, 360, 180)
        val cell = 2 * east / 360
        fun box(x0: Double, y0: Double, x1: Double, y1: Double) =
            factory.createPolygon(arrayOf(Coordinate(x0, y0), Coordinate(x1, y0), Coordinate(x1, y1), Coordinate(x0, y1), Coordinate(x0, y0)))
        val lonLat = grid.rasterize(listOf(box(-180.0, -10.0, -170.0, 10.0)))
        val inGrid = grid.rasterize(listOf(box(-east, -1e6, -east + 4 * cell, 1e6)), crs = grid.crs)
        for ((name, counts) in listOf("longitudes and latitudes" to lonLat, "the coordinates of the grid" to inGrid)) {
            val columns = counts.indices.filter { counts[it] > 0 }.map { it % 360 }.toSet()
            assertTrue(columns.isNotEmpty() && columns.all { it <= 10 }, "In $name: the columns ${columns.sorted()}")
        }
        // Four columns wide, from the western edge; 1000 km north and south of the equator: 11 rows of 93 km each side
        assertEquals((0 until 4).toSet(), inGrid.indices.filter { inGrid[it] > 0 }.map { it % 360 }.toSet())
    }
}
