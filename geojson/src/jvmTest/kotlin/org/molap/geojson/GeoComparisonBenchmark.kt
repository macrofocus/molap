/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geojson

import org.molap.io.ByteArraySink
import org.molap.parquet.Codec
import org.molap.parquet.ParquetOptions
import org.molap.parquet.readParquet
import org.molap.parquet.writeParquet
import org.macrofocus.kts.geom.Coordinate
import org.macrofocus.kts.geom.Envelope
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.GeometryFactory
import org.macrofocus.kts.geom.Point
import org.macrofocus.kts.geom.prep.PreparedGeometryFactory
import org.macrofocus.kts.index.strtree.STRtree
import org.molap.dataframe.DataFrame
import org.molap.dataframe.SpatialPredicate
import org.molap.dataframe.buffer
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.readValues
import org.molap.dataframe.clip
import org.molap.dataframe.dissolve
import org.molap.dataframe.overlay
import org.molap.dataframe.sjoin
import org.molap.dataframe.sjoinNearest
import org.molap.dataframe.take
import org.molap.dataframe.toCrs
import org.molap.shapefile.ShapefileDataFrame
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Times MOLAP on the geodata the benchmark of GeoPandas times too (benchmark/python_benchmark.py, which makes
 * them): reading GeoJSON and Shapefiles (the latter in the Swiss LV95 projection, read as it is and converted to
 * WGS84), and the spatial work GeoPandas does on whole frames (areas, centroids, bounds, an intersection query with
 * and without an index, buffers, spatial and nearest joins, a dissolve, an overlay, a clip): MOLAP's own buffer,
 * sjoin, sjoinNearest, dissolve, overlay and clip, the others written here
 * with JTS on the geometries of the rows, as a user of MOLAP would, and marked so in the results.
 *
 * Runs only with GEO_BENCHMARK_DIR, the directory of the files (polygons.geojson, parcels.shp/.dbf/.prj/.cpg,
 * points.csv); the results are written there (results-geo-jvm.csv).
 */
class GeoComparisonBenchmark {
    private val dir: File? = System.getenv("GEO_BENCHMARK_DIR")?.let(::File)?.takeIf { File(it, "parcels.shp").exists() }

    private class Result(val name: String, val ms: Double, val note: String)

    private val results = mutableListOf<Result>()

    private fun median(warmup: Int, runs: Int, block: () -> Any?): Double {
        repeat(warmup) { val _ = block() }
        val times = DoubleArray(runs) {
            val start = System.nanoTime()
            val _ = block()
            (System.nanoTime() - start) / 1e6
        }
        times.sort()
        return times[runs / 2]
    }

    /** More warm-up runs and timed runs than an operation asks for (GEO_BENCHMARK_WARMUP, GEO_BENCHMARK_RUNS). */
    private val minimumWarmup = System.getenv("GEO_BENCHMARK_WARMUP")?.toInt() ?: 0
    private val minimumRuns = System.getenv("GEO_BENCHMARK_RUNS")?.toInt() ?: 0

    /** The operations timed, those whose name matches GEO_BENCHMARK_ONLY (a regular expression) if given. */
    private val only = System.getenv("GEO_BENCHMARK_ONLY")?.let { Regex(it, RegexOption.IGNORE_CASE) }

    private fun time(name: String, warmup: Int = 2, runs: Int = 5, note: String = "", block: () -> Any?) {
        if (only != null && !only.containsMatchIn(name)) return
        System.gc()
        val ms = median(maxOf(warmup, minimumWarmup), maxOf(runs, minimumRuns), block)
        results += Result(name, ms, note)
        println(String.format(Locale.ROOT, "%-55s %10.2f ms  %s", name, ms, note))
    }

    private fun geometries(frame: DataFrame<Int, String, Any?>): List<Geometry> =
        frame.rows().map { frame.getValueAt(it, ShapefileDataFrame.GEOMETRY) as Geometry }.toList()

    @Test
    fun compare() {
        val dir = dir ?: return println("GEO_BENCHMARK_DIR not set (or without parcels.shp): the geo benchmark is skipped")
        println("JVM ${System.getProperty("java.version")}, files in $dir")

        val geojson = File(dir, "polygons.geojson").readText()
        val shp = File(dir, "parcels.shp").readBytes()
        val dbf = File(dir, "parcels.dbf").readBytes()
        val prj = File(dir, "parcels.prj").readText()
        val cpg = File(dir, "parcels.cpg").takeIf { it.exists() }?.readText()

        val parcels = ShapefileDataFrame(shp, dbf, cpg)
        val n = parcels.rowCount
        val wgs84 = ShapefileDataFrame(shp, dbf, cpg, prj)
        assertTrue(wgs84.coordinateSystem?.isSupported == true, "the projection of parcels.prj is not supported: $prj")
        val c = (wgs84.getValueAt(0, ShapefileDataFrame.GEOMETRY) as Geometry).envelopeInternal.centre()!!
        assertTrue(c.x in 5.0..11.0 && c.y in 45.0..48.5, "parcel 0 converted to $c")

        time("read GeoJSON ($n polygons)") { DataFrame.readGeoJson(geojson).let { it.getValueAt(0, "geometry"); it.rowCount } }
        assertEquals(n, DataFrame.readGeoJson(geojson).rowCount)
        time("read Shapefile ($n polygons, LV95)") { ShapefileDataFrame(shp, dbf, cpg).rowCount }
        time("read Shapefile, convert to WGS84") { ShapefileDataFrame(shp, dbf, cpg, prj).rowCount }

        val lv95 = org.molap.geometry.CoordinateSystem.epsg(2056)
        time("reproject $n polygons LV95 to WGS84", note = "toCrs") {
            parcels.toCrs(ShapefileDataFrame.GEOMETRY, org.molap.geometry.CoordinateSystem.WGS84_DEGREES, lv95).readValues(ShapefileDataFrame.GEOMETRY).size
        }

        val shapes = geometries(parcels)
        time("total area", note = "JTS per row") { shapes.sumOf { it.area } }
        time("centroids", note = "JTS per row") { shapes.sumOf { it.centroid.x } }
        time("bounds of all geometries", note = "JTS per row") { Envelope().apply { shapes.forEach { expandToInclude(it.envelopeInternal) } } }

        val factory = GeometryFactory()
        val env = Envelope().apply { shapes.forEach { expandToInclude(it.envelopeInternal) } }
        val query = factory.toGeometry(Envelope(env.minX + env.width * 0.4, env.minX + env.width * 0.6, env.minY + env.height * 0.4, env.minY + env.height * 0.6))
        time("intersects a query rectangle (no index)", note = "JTS per row") {
            val prepared = PreparedGeometryFactory.prepare(query)
            shapes.count { prepared.intersects(it) }
        }
        time("intersects a query rectangle (build STRtree + query)", note = "JTS STRtree, hand-written") {
            val tree = STRtree()
            shapes.forEachIndexed { i, g -> tree.insert(g.envelopeInternal, i) }
            val prepared = PreparedGeometryFactory.prepare(query)
            tree.query(query.envelopeInternal)!!.count { prepared.intersects(shapes[it as Int]) }
        }
        time("buffer 10 m, total area", warmup = 1, runs = 3, note = "buffer") {
            parcels.buffer(ShapefileDataFrame.GEOMETRY, 10.0).readValues(ShapefileDataFrame.GEOMETRY).sumOf { (it as Geometry).area }
        }

        val points: List<Point> = File(dir, "points.csv").useLines { lines ->
            lines.drop(1).map { line -> val (x, y) = line.split(','); factory.createPoint(Coordinate(x.toDouble(), y.toDouble())) }.toList()
        }
        val pointFrame = columnStoreOf(ShapefileDataFrame.GEOMETRY to dataColumnOf(Geometry::class, points))
        time("spatial join ${points.size} points within polygons", warmup = 1, runs = 3, note = "sjoin") {
            pointFrame.sjoin(parcels, ShapefileDataFrame.GEOMETRY, SpatialPredicate.WITHIN).rowCount
        }
        val tree = STRtree()
        shapes.forEachIndexed { i, g -> tree.insert(g.envelopeInternal, i) }
        assertEquals(points.sumOf { p -> tree.query(p.envelopeInternal)!!.count { shapes[it as Int].contains(p) } },
            pointFrame.sjoin(parcels, ShapefileDataFrame.GEOMETRY, SpatialPredicate.WITHIN).rowCount)

        val nearestPoints = minOf(points.size, 20_000)
        val somePoints = columnStoreOf(ShapefileDataFrame.GEOMETRY to dataColumnOf(Geometry::class, points.take(nearestPoints)))
        time("nearest join $nearestPoints points to polygons", warmup = 1, runs = 3, note = "sjoinNearest") {
            somePoints.sjoinNearest(parcels, ShapefileDataFrame.GEOMETRY).rowCount
        }

        val few = minOf(n, 5000)
        val head = parcels.take(few)
        time("dissolve $few polygons by canton (union)", warmup = 1, runs = 3, note = "dissolve") {
            head.dissolve(ShapefileDataFrame.GEOMETRY, "canton").rowCount
        }

        // a grid of 20 × 20 cells over the extent of the parcels, as the benchmark of GeoPandas makes it
        val grid = columnStoreOf(
            "cell" to dataColumnOf(Int::class, List(400) { it }),
            ShapefileDataFrame.GEOMETRY to dataColumnOf(Geometry::class, List(400) { k ->
                val cx = k % 20
                val cy = k / 20
                factory.toGeometry(Envelope(env.minX + env.width * cx / 20, env.minX + env.width * (cx + 1) / 20, env.minY + env.height * cy / 20, env.minY + env.height * (cy + 1) / 20))
            }),
        )
        time("overlay $few polygons with a grid of 400 cells (intersection)", warmup = 1, runs = 3, note = "overlay") {
            head.overlay(grid, ShapefileDataFrame.GEOMETRY).rowCount
        }
        time("clip $n polygons to a rectangle", warmup = 1, runs = 3, note = "clip") {
            parcels.clip(ShapefileDataFrame.GEOMETRY, query).rowCount
        }

        time("write GeoJSON ($n polygons)") { ByteArrayOutputStream().also { parcels.writeGeoJson(it) }.size() }

        // GeoParquet: polygons.parquet (the polygons in WGS84, written by GeoPandas) read whole, then written with
        // Snappy in memory, as GeoPandas does
        val geoparquet = File(dir, "polygons.parquet")
        if (geoparquet.exists()) {
            time("read GeoParquet ($n polygons)", note = "readParquet") { DataFrame.readParquet(geoparquet).rowCount }
            val polygons = DataFrame.readParquet(geoparquet)
            assertEquals(n, polygons.rowCount)
            val area = polygons.readValues("geometry").sumOf { (it as Geometry).area }
            assertEquals(DataFrame.readGeoJson(geojson).readValues("geometry").sumOf { (it as Geometry).area }, area, 1e-9 * n)
            val snappy = ParquetOptions(codec = Codec.SNAPPY)
            time("write GeoParquet ($n polygons)", note = "writeParquet") { ByteArraySink().also { polygons.writeParquet(it, snappy) }.toByteArray().size }
            val written = ByteArraySink().also { polygons.writeParquet(it, snappy) }.toByteArray()
            val back = DataFrame.readParquet(java.io.ByteArrayInputStream(written))
            assertEquals(area, back.readValues("geometry").sumOf { (it as Geometry).area }, 1e-9 * n)
            // read back by GeoPandas in python_benchmark.py geo
            File(dir, "molap-written-polygons.parquet").writeBytes(written)
        }

        // the results of all the operations only: those of some would replace the others
        if (only == null) File(dir, "results-geo-jvm.csv").bufferedWriter().use { w ->
            w.append("operation,molap_ms,molap_note\n")
            for (r in results) w.append("\"${r.name}\",${String.format(Locale.ROOT, "%.4f", r.ms)},\"${r.note}\"\n")
        }
    }
}
