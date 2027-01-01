/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import net.sf.geographiclib.GeodesicMask
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.GeometryCollection
import org.macrofocus.kts.geom.LineString
import org.macrofocus.kts.geom.Polygon
import org.macrofocus.kts.io.WKTReader
import org.junit.Assume.assumeTrue
import org.molap.dataframe.DataFrame
import org.molap.parquet.readParquet
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import net.sf.geographiclib.Geodesic as ReferenceGeodesic
import net.sf.geographiclib.PolygonArea as ReferencePolygonArea

/**
 * The port of GeographicLib (Geodesic.kt, PolygonArea.kt) against GeographicLib-Java 2.2 itself: inverse problems of
 * every kind on several ellipsoids, random polygons, the polygons of CShapes 2.0 (when their file is given),
 * and the expected values of [GeodesicCases] (commonTest).
 */
class GeographicLibTest {
    private val mask = GeodesicMask.DISTANCE or GeodesicMask.AREA or GeodesicMask.AZIMUTH

    /** The largest relative difference seen, and how many values were not identical. */
    private class Differences(val name: String) {
        var largest = 0.0
        var count = 0
        var different = 0
        var worst = ""

        fun add(expected: Double, actual: Double, floor: Double, case: () -> String) {
            count++
            if (expected == actual || (expected.isNaN() && actual.isNaN())) return
            different++
            val d = if (expected.isNaN() || actual.isNaN()) Double.POSITIVE_INFINITY else abs(actual - expected) / max(abs(expected), floor)
            if (d > largest) {
                largest = d
                worst = "${case()}: $actual, not $expected"
            }
        }

        override fun toString() = "$name: $count values, $different not identical, largest relative difference $largest${if (worst.isEmpty()) "" else " ($worst)"}"
    }

    private fun degreesOff(random: Random): Double = (if (random.nextBoolean()) 1 else -1) * 10.0.pow(-random.nextInt(1, 13))

    /** Inverse problems of every kind: uniform, nearly antipodal, equatorial, meridional, polar, short, coincident. */
    private fun inverseProblems(random: Random, n: Int): List<DoubleArray> {
        val problems = ArrayList<DoubleArray>()
        fun lat() = random.nextDouble(-90.0, 90.0)
        fun lon() = random.nextDouble(-180.0, 180.0)
        repeat(n) {
            val lat1 = lat()
            val lon1 = lon()
            problems += doubleArrayOf(lat1, lon1, lat(), lon())
            // nearly antipodal
            problems += doubleArrayOf(lat1, lon1, -lat1 + degreesOff(random), lon1 + 180 + degreesOff(random))
            problems += doubleArrayOf(lat1, lon1, -lat1, lon1 + 180 - random.nextDouble(0.0, 1.0))
            // on and near the equator, up to and past f 180° from antipodal
            problems += doubleArrayOf(0.0, lon1, 0.0, lon1 + random.nextDouble(-180.0, 180.0))
            problems += doubleArrayOf(0.0, 0.0, 0.0, 180 - random.nextDouble(0.0, 1.0))
            problems += doubleArrayOf(degreesOff(random), lon1, degreesOff(random), lon1 + 180 - random.nextDouble(0.0, 1.0))
            // meridional, through a pole or not
            problems += doubleArrayOf(lat1, lon1, lat(), lon1)
            problems += doubleArrayOf(lat1, lon1, lat(), lon1 + 180)
            problems += doubleArrayOf(lat1, lon1, lat(), lon1 + degreesOff(random))
            // at a pole and near one
            problems += doubleArrayOf(if (random.nextBoolean()) 90.0 else -90.0, lon1, lat(), lon())
            problems += doubleArrayOf(90 - 10.0.pow(-random.nextInt(1, 13)), lon1, -90 + 10.0.pow(-random.nextInt(1, 13)), lon())
            problems += doubleArrayOf(-90.0, lon1, -90.0, lon())
            // short, and coincident
            problems += doubleArrayOf(lat1, lon1, lat1 + degreesOff(random), lon1 + degreesOff(random))
            problems += doubleArrayOf(lat1, lon1, lat1, lon1)
            // whole degrees, and longitudes past ±180
            problems += doubleArrayOf(random.nextInt(-90, 91).toDouble(), random.nextInt(-180, 181).toDouble(), random.nextInt(-90, 91).toDouble(), random.nextInt(-180, 181).toDouble())
            problems += doubleArrayOf(lat1, lon1 + 360 * random.nextInt(-3, 4), lat(), lon() + 360 * random.nextInt(-3, 4))
        }
        return problems
    }

    @Test
    fun solvesTheInverseProblemAsGeographicLib() {
        val random = Random(20261130)
        val report = StringBuilder()
        // WGS84, then ellipsoids flatter, prolate, a sphere, and some too eccentric for the astroid (|n| > 0.1)
        for (f in listOf(1 / 298.257223563, 1 / 150.0, -1 / 150.0, 0.0, 1 / 50.0, -1 / 50.0, 0.2, -0.2)) {
            val reference = ReferenceGeodesic(6378137.0, f)
            val inverse = GeodesicInverse(Ellipsoid(6378137.0, f).geodesic)
            val distances = Differences("s12")
            val areas = Differences("S12")
            val arcs = Differences("a12")
            val azimuths = Differences("azi1, azi2")
            for ((lat1, lon1, lat2, lon2) in inverseProblems(random, if (f == 1 / 298.257223563) 20_000 else 2_000)) {
                val expected = reference.Inverse(lat1, lon1, lat2, lon2, mask)
                inverse.solve(lat1, lon1, lat2, lon2, area = true)
                val case = { "f = $f, $lat1 $lon1 $lat2 $lon2" }
                distances.add(expected.s12, inverse.s12, 1.0, case)
                areas.add(expected.S12, inverse.areaS12, 1.0, case)
                arcs.add(expected.a12, inverse.a12, 1e-9, case)
                azimuths.add(expected.azi1, inverse.azi1, 1.0, case)
                azimuths.add(expected.azi2, inverse.azi2, 1.0, case)
            }
            report.append("f = $f\n  $distances\n  $areas\n  $arcs\n  $azimuths\n")
            for (d in listOf(distances, areas, arcs, azimuths)) assertTrue(d.largest <= 1e-9, "f = $f, $d")
        }
        println(report)
    }

    @Test
    fun polygonsAsGeographicLib() {
        val random = Random(42)
        val area = Differences("area")
        val perimeter = Differences("perimeter")
        val length = Differences("length")
        val geodesic = Ellipsoid.WGS84.geodesic
        repeat(5_000) { k ->
            // star-shaped polygons anywhere (across the antimeridian, around the poles), and random self-intersecting ones
            val n = random.nextInt(3, 60)
            val vertices = if (k % 4 == 3) {
                List(n) { doubleArrayOf(random.nextDouble(-90.0, 90.0), random.nextDouble(-180.0, 180.0)) }
            } else {
                val lat = random.nextDouble(-90.0, 90.0)
                val lon = random.nextDouble(-180.0, 180.0)
                val radius = 10.0.pow(random.nextDouble(-4.0, 1.8))
                val angles = List(n) { random.nextDouble(0.0, 360.0) }.sorted()
                angles.map { a ->
                    val r = radius * random.nextDouble(0.3, 1.0)
                    doubleArrayOf((lat + r * kotlin.math.sin(Math.toRadians(a))).coerceIn(-90.0, 90.0), lon + r * kotlin.math.cos(Math.toRadians(a)))
                }
            }
            val closed = vertices + listOf(vertices[0])
            val ours = PolygonArea(geodesic, polyline = false)
            val theirs = ReferencePolygonArea(ReferenceGeodesic.WGS84, false)
            val ourLine = PolygonArea(geodesic, polyline = true)
            val theirLine = ReferencePolygonArea(ReferenceGeodesic.WGS84, true)
            for ((lat, lon) in closed) {
                ours.addPoint(lat, lon)
                theirs.AddPoint(lat, lon)
                ourLine.addPoint(lat, lon)
                theirLine.AddPoint(lat, lon)
            }
            for (reverse in listOf(false, true)) for (sign in listOf(false, true)) {
                val expected = theirs.Compute(reverse, sign)
                val actual = ours.compute(reverse, sign)
                area.add(expected.area, actual.area, 1.0) { "polygon $k ($reverse, $sign)" }
                perimeter.add(expected.perimeter, actual.perimeter, 1.0) { "polygon $k" }
                assertEquals(expected.num, actual.count)
            }
            length.add(theirLine.Compute().perimeter, ourLine.compute().perimeter, 1.0) { "line $k" }
        }
        println("Random polygons\n  $area\n  $perimeter\n  $length")
        for (d in listOf(area, perimeter, length)) assertTrue(d.largest <= 1e-9, d.toString())
    }

    // ---- the area and the length of a geometry, with GeographicLib-Java

    private fun referenceRing(ring: LineString, polyline: Boolean): Double {
        val polygon = ReferencePolygonArea(ReferenceGeodesic.WGS84, polyline)
        val sequence = ring.coordinateSequence!!
        for (i in 0 until sequence.size()) polygon.AddPoint(sequence.getY(i), sequence.getX(i))
        val result = polygon.Compute(false, true)
        return if (polyline) result.perimeter else abs(result.area)
    }

    private fun referenceArea(g: Geometry): Double = when (g) {
        is Polygon -> if (g.isEmpty) 0.0 else referenceRing(g.exteriorRing!!, false) - (0 until g.getNumInteriorRing()).sumOf { referenceRing(g.getInteriorRingN(it), false) }
        is GeometryCollection -> (0 until g.numGeometries).sumOf { referenceArea(g.getGeometryN(it)) }
        else -> 0.0
    }

    private fun referenceLength(g: Geometry): Double = when (g) {
        is LineString -> if (g.isEmpty) 0.0 else referenceRing(g, true)
        // The exterior ring, as pyproj's geometry_length
        is Polygon -> if (g.isEmpty) 0.0 else referenceRing(g.exteriorRing!!, true)
        is GeometryCollection -> (0 until g.numGeometries).sumOf { referenceLength(g.getGeometryN(it)) }
        else -> 0.0
    }

    /**
     * The expected values of the common tests are GeographicLib-Java's (they are printed here when they are not): to
     * 1e-14 relatively, as on another machine its last bits may differ (see GeodesicCases), the azimuths and S12 of
     * GeographicLib's hard cases only within their conditioning.
     */
    @Test
    fun commonCasesAreGeographicLibs() {
        val wkt = WKTReader()
        val wrong = ArrayList<String>()
        fun close(expected: Double, actual: Double, absolute: Double = 0.0) = abs(actual - expected) <= max(1e-14 * abs(expected), absolute)
        for (c in GeodesicCases.areas) {
            val g = wkt.read(c.wkt)
            val area = referenceArea(g)
            val length = referenceLength(g)
            if (!close(c.area, area) || !close(c.length, length)) wrong += "AreaCase(\"${c.name}\", \"${c.wkt}\", $area, $length)"
        }
        for (c in GeodesicCases.inverses) {
            val r = ReferenceGeodesic.WGS84.Inverse(c.lat1, c.lon1, c.lat2, c.lon2, mask)
            val azimuth = if (c.illConditioned) InverseCase.ILL_CONDITIONED_AZIMUTH else 1e-12
            val s12 = if (c.illConditioned) InverseCase.ILL_CONDITIONED_S12 else 1e-3
            if (!close(c.s12, r.s12, 1e-12) || !close(c.areaS12, r.S12, s12) || !close(c.azi1, r.azi1, azimuth) || !close(c.azi2, r.azi2, azimuth)) {
                wrong += "InverseCase(${c.lat1}, ${c.lon1}, ${c.lat2}, ${c.lon2}, ${r.s12}, ${r.S12}, ${r.azi1}, ${r.azi2})"
            }
        }
        assertTrue(wrong.isEmpty(), "Not GeographicLib-Java's values:\n" + wrong.joinToString("\n"))
    }

    /**
     * The polygons of CShapes 2.0 (710 states and territories, 1886 to 2019, https://icr.ethz.ch/data/cshapes/) as
     * GeoParquet, in the file of the system property `molap.test.cshapes`; skipped without.
     */
    @Test
    fun cshapesAsGeographicLib() {
        val path = System.getProperty("molap.test.cshapes")
        assumeTrue("No molap.test.cshapes", path != null)
        val file = File(path)
        val df = DataFrame.readParquet(file)
        val all = Differences("area, all")
        val of2019 = Differences("area, 2019")
        val lengths = Differences("length, all")
        var vertices = 0L
        var ours = 0L
        var theirs = 0L
        for (row in 0 until df.rowCount) {
            val g = df.getValueAt(row, "geometry") as Geometry
            vertices += g.numPoints
            var t = System.nanoTime()
            val area = g.geodesicArea()
            val length = g.geodesicLength()
            ours += System.nanoTime() - t
            t = System.nanoTime()
            val expectedArea = referenceArea(g)
            val expectedLength = referenceLength(g)
            theirs += System.nanoTime() - t
            val name = { "${df.getValueAt(row, "country_name")} ${df.getValueAt(row, "start")}" }
            all.add(expectedArea, area, 1.0, name)
            lengths.add(expectedLength, length, 1.0, name)
            val start = df.getValueAt(row, "start") as String
            val end = df.getValueAt(row, "end") as String
            if (start <= "2019-12-31" && end >= "2019-01-01") of2019.add(expectedArea, area, 1.0, name)
        }
        println("CShapes 2.0, ${df.rowCount} rows, $vertices vertices (${ours / 1_000_000} ms here, ${theirs / 1_000_000} ms by GeographicLib-Java)\n  $all\n  $of2019\n  $lengths")
        assertEquals(710, df.rowCount)
        for (d in listOf(all, of2019, lengths)) assertTrue(d.largest <= 1e-9, d.toString())
    }
}
