/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.io.WKTReader
import org.molap.dataframe.area
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A geometry (its WKT, in longitudes and latitudes) with its area (m²) and length (m) on WGS84. */
internal class AreaCase(val name: String, val wkt: String, val area: Double, val length: Double)

/**
 * An inverse problem on WGS84 and its distance (m), area term S12 (m²) and azimuths (degrees). [illConditioned]: its
 * azimuths and S12 depend on the last bit of the sines and cosines of the platform (see [GeodesicCases]), only its
 * distance does not.
 */
internal class InverseCase(
    val lat1: Double, val lon1: Double, val lat2: Double, val lon2: Double,
    val s12: Double, val areaS12: Double, val azi1: Double, val azi2: Double,
    val illConditioned: Boolean = false,
) {
    /** How far the azimuths (degrees) and S12 (m²) of another platform may be, where they are [illConditioned]. */
    companion object {
        const val ILL_CONDITIONED_AZIMUTH = 1e-4
        const val ILL_CONDITIONED_S12 = 1e8
    }
}

/**
 * The expected values below are GeographicLib-Java 2.1's (`Geodesic.WGS84.Inverse` with DISTANCE | AREA | AZIMUTH;
 * `PolygonArea` on each ring, every vertex added, the area as |exterior| − Σ |holes| summed over the polygons, the
 * length as the sum of the polylines of the lines and the exterior rings, as pyproj's), printed by GeographicLibTest (jvmTest), which checks
 * them against it on every run.
 *
 * Recorded on one machine: GeographicLib-Java's last bits depend on the JVM's Math.sin, Math.cos… On an x86-64
 * HotSpot (its own routines for them, not fdlibm's) the pole and Fiji cases differ by 1e-15 relatively, and in
 * GeographicLib's hard cases (52.78° and 48.52° to nearly their antipodes, the azimuths about 90°) the azimuths by
 * 4e-5° and S12 by 5.7e7 m², the distance not: with -XX:-UseLibmIntrinsic it gives the values below. Hence the
 * tolerances, here and in GeographicLibTest; molap and GeographicLib-Java on the same JVM stay identical to the bit.
 */
internal object GeodesicCases {
    val areas = listOf(
        AreaCase(
            "Antarctica, along the pole",
            "POLYGON ((-180 -90, -180 -63, -150 -70, -120 -72, -90 -66, -60 -64, -30 -75, 0 -70, 30 -69, 60 -67, 90 -66, 120 -66, 150 -68, 180 -63, 180 -90, -180 -90))",
            1.7936682361993812E13, 2.2114227450452138E7,
        ),
        AreaCase("around the south pole", "POLYGON ((0 -75, 90 -75, 180 -75, -90 -75, 0 -75))", 5.675589270501906E12, 9420632.83078988),
        AreaCase("around the north pole", "POLYGON ((0 80, -60 82, -120 80, 180 81, 120 80, 60 82, 0 80))", 2.703600446884375E12, 6206049.026793323),
        AreaCase(
            "Fiji, across the antimeridian",
            "POLYGON ((177 -19, 179.5 -19.2, -178.5 -18.5, -179.8 -16, 178.5 -16.2, 177 -17.5, 177 -19))",
            1.217991727634708E11, 1362142.1244283938,
        ),
        AreaCase(
            "Fiji, longitudes past 180",
            "POLYGON ((177 -19, 179.5 -19.2, 181.5 -18.5, 180.2 -16, 178.5 -16.2, 177 -17.5, 177 -19))",
            1.217991727634708E11, 1362142.1244283938,
        ),
        AreaCase(
            "Fiji, split at the antimeridian",
            "MULTIPOLYGON (((178 -17, 180 -17, 180 -16, 178 -16, 178 -17)), ((-180 -17, -179 -17, -179 -16, -180 -16, -180 -17)))",
            3.544643349865314E10, 1083214.3807638139,
        ),
        AreaCase(
            "Russia, across the antimeridian",
            "POLYGON ((30 50, 60 50, 100 50, 140 45, 170 60, -170 65, -175 70, 180 75, 140 77, 100 78, 60 75, 30 70, 30 50))",
            2.0442297060272082E13, 1.9401367733161025E7,
        ),
        AreaCase(
            "holes",
            "POLYGON ((0 0, 10 0, 10 10, 0 10, 0 0), (2 2, 2 4, 4 4, 4 2, 2 2), (6 6, 6 8, 8 8, 8 6, 6 6))",
            1.129822660888127E12, 4421256.128970485,
        ),
        AreaCase(
            "multipolygon",
            "MULTIPOLYGON (((0 0, 10 0, 10 10, 0 10, 0 0), (2 2, 2 4, 4 4, 4 2, 2 2)), ((5.9 45.8, 10.5 45.8, 10.5 47.8, 5.9 47.8, 5.9 45.8)), ((-73.78 40.64, 103.99 1.36, 151.18 -33.95, -73.78 40.64)))",
            1.2896071313498133E14, 4.321772460093815E7,
        ),
        AreaCase(
            "collection",
            "GEOMETRYCOLLECTION (POINT (1 1), LINESTRING (0 0, 1 1), POLYGON ((20 20, 21 20, 21 21, 20 21, 20 20)))",
            1.1548563398867828E10, 586937.9608237687,
        ),
        AreaCase("line", "LINESTRING (-0.1276 51.5072, 2.3522 48.8566, 13.405 52.52)", 0.0, 1223596.2073957822),
        AreaCase("nearly antipodal line", "MULTILINESTRING ((0 0.5, 179.7 -0.4999), (10 30, -170.1 -30.0001))", 0.0, 3.9998612838286854E7),
        AreaCase("point", "POINT (7.44 46.95)", 0.0, 0.0),
        AreaCase("empty", "POLYGON EMPTY", 0.0, 0.0),
    )

    val inverses = listOf(
        // JFK to Singapore
        InverseCase(40.64, -73.78, 1.36, 103.99, 1.534751294051294E7, 1.2338087426120425E14, 3.3057734780176125, 177.48784020815515),
        // nearly antipodal: the astroid's starting point
        InverseCase(30.0, 0.0, -30.0001, 179.9, 2.000299754100613E7, -1.1184051901594823E14, 168.97220400522693, 11.027807189837342),
        InverseCase(0.1, 0.0, -0.1, 179.8, 2.000023943772467E7, 9.996045803450217E13, 19.368657011075815, 160.6313429889242),
        // GeographicLib's own hard cases (the reasons for tol1_ and for forcing bet2 = -bet1)
        InverseCase(52.784459512564, 0.0, -52.784459512563990912, 179.634407464943777557, 1.9991596095171604E7, 5.691761782537448E7, 89.99995976945335, 90.00004024549084, illConditioned = true),
        InverseCase(48.522876735459, 0.0, -48.52287673545898293, 179.599720456223079643, 1.9989144773857698E7, 5.0324578354273066E7, 89.9999644190354, 90.00003559639786, illConditioned = true),
        // equatorial: along it, and within f 180° of antipodal (over the poles)
        InverseCase(0.0, 0.0, 0.0, 90.0, 1.0018754171394622E7, 0.0, 90.0, 90.0),
        InverseCase(0.0, 0.0, 0.0, 179.5, 1.9980861908890963E7, 4.805205851606535E13, 55.966495140158635, 124.03350485984137),
        // meridional, and across the pole
        InverseCase(-30.0, 10.0, 60.0, 10.0, 9974186.217430897, 0.0, 0.0, 0.0),
        InverseCase(40.0, 10.0, 50.0, 190.0, 1.003355538659078E7, 1.2751640543102211E14, 0.0, 180.0),
        // from a pole, between poles, at a pole
        InverseCase(90.0, 0.0, -45.0, 30.0, 1.4986910107290467E7, 2.1252734238503688E13, 150.0, 180.0),
        InverseCase(90.0, 0.0, -90.0, 0.0, 2.0003931458625447E7, 0.0, 180.0, 180.0),
        InverseCase(-90.0, 0.0, -90.0, 180.0, 0.0, -1.2751640543102211E14, 180.0, 0.0),
        // coincident, and short
        InverseCase(20.001, 0.0, 20.001, 0.0, 0.0, 0.0, 180.0, 180.0),
        InverseCase(46.95108, 7.43863, 46.95109, 7.43864, 1.3473610415469202, 5166144.281037728, 34.402021728425126, 34.40202903613707),
    )
}

/** The geodesic areas and lengths of molap (GeographicLib ported), on every platform. */
class GeodesicAreaTest {
    private val wkt = WKTReader()

    /** [actual] within [relative] of [expected] (or within [absolute] where that is larger). */
    private fun assertClose(expected: Double, actual: Double, message: String, relative: Double = 1e-9, absolute: Double = 1e-6) {
        assertTrue(abs(actual - expected) <= max(relative * abs(expected), absolute), "$message: $actual, not $expected")
    }

    @Test
    fun solvesTheInverseProblemAsGeographicLib() {
        // Where the sines and cosines differ from those the values were recorded with by an ulp (JS, Wasm, an x86-64
        // JVM; see GeodesicCases), within the conditioning of the problem: a nanometer on the line of 1.35 m (its
        // coordinates known to an ulp, 1e-9 m), 0.05 m² on S12 (the sum of terms of 1e14 m², known to about 0.1 m²),
        // 1e-8° on the azimuths of that line; the azimuths and S12 of GeographicLib's hard cases much less
        val inverse = GeodesicInverse(Ellipsoid.WGS84.geodesic)
        for (c in GeodesicCases.inverses) {
            val name = "${c.lat1} ${c.lon1} ${c.lat2} ${c.lon2}"
            inverse.solve(c.lat1, c.lon1, c.lat2, c.lon2, area = true)
            val azimuth = if (c.illConditioned) InverseCase.ILL_CONDITIONED_AZIMUTH else 1e-6
            assertClose(c.s12, inverse.s12, "s12 of $name")
            assertClose(c.areaS12, inverse.areaS12, "S12 of $name", absolute = if (c.illConditioned) InverseCase.ILL_CONDITIONED_S12 else 1.0)
            assertClose(c.azi1, inverse.azi1, "azi1 of $name", absolute = azimuth)
            assertClose(c.azi2, inverse.azi2, "azi2 of $name", absolute = azimuth)
        }
    }

    @Test
    fun measuresAsGeographicLib() {
        for (c in GeodesicCases.areas) {
            val g = wkt.read(c.wkt)
            assertClose(c.area, g.geodesicArea(), "area of ${c.name}")
            assertClose(c.length, g.geodesicLength(), "length of ${c.name}")
        }
    }

    @Test
    fun ringsOrientedEitherWay() {
        // every polygon reversed (its exterior ring and its holes), and the holes oriented as the exterior
        for (c in GeodesicCases.areas) {
            val g = wkt.read(c.wkt)
            assertClose(g.geodesicArea(), g.reverse().geodesicArea(), "area of ${c.name} reversed", relative = 1e-12)
        }
        val holes = wkt.read("POLYGON ((0 0, 10 0, 10 10, 0 10, 0 0), (2 2, 2 4, 4 4, 4 2, 2 2), (6 6, 6 8, 8 8, 8 6, 6 6))")
        val sameWay = wkt.read("POLYGON ((0 0, 10 0, 10 10, 0 10, 0 0), (2 2, 4 2, 4 4, 2 4, 2 2), (6 6, 8 6, 8 8, 6 8, 6 6))")
        val clockwise = wkt.read("POLYGON ((0 0, 0 10, 10 10, 10 0, 0 0), (2 2, 2 4, 4 4, 4 2, 2 2), (6 6, 8 6, 8 8, 6 8, 6 6))")
        assertClose(holes.geodesicArea(), sameWay.geodesicArea(), "holes oriented as the exterior", relative = 1e-12)
        assertClose(holes.geodesicArea(), clockwise.geodesicArea(), "a clockwise exterior", relative = 1e-12)
        assertTrue(holes.geodesicArea() > 0)
    }

    @Test
    fun holesAndParts() {
        val shell = wkt.read("POLYGON ((0 0, 10 0, 10 10, 0 10, 0 0))").geodesicArea()
        val hole1 = wkt.read("POLYGON ((2 2, 2 4, 4 4, 4 2, 2 2))").geodesicArea()
        val hole2 = wkt.read("POLYGON ((6 6, 6 8, 8 8, 8 6, 6 6))").geodesicArea()
        val holes = wkt.read("POLYGON ((0 0, 10 0, 10 10, 0 10, 0 0), (2 2, 2 4, 4 4, 4 2, 2 2), (6 6, 6 8, 8 8, 8 6, 6 6))")
        assertClose(shell - hole1 - hole2, holes.geodesicArea(), "a polygon less its holes", relative = 1e-15)
        // a multipolygon: the sum of its polygons
        val parts = listOf(
            "POLYGON ((0 0, 10 0, 10 10, 0 10, 0 0), (2 2, 2 4, 4 4, 4 2, 2 2))",
            "POLYGON ((5.9 45.8, 10.5 45.8, 10.5 47.8, 5.9 47.8, 5.9 45.8))",
            "POLYGON ((-73.78 40.64, 103.99 1.36, 151.18 -33.95, -73.78 40.64))",
        ).sumOf { wkt.read(it).geodesicArea() }
        val multipolygon = GeodesicCases.areas.first { it.name == "multipolygon" }
        assertClose(parts, wkt.read(multipolygon.wkt).geodesicArea(), "a multipolygon", relative = 1e-15)
        // the perimeter: the exterior ring, as pyproj's geometry_length
        val perimeter = wkt.read("LINESTRING (0 0, 10 0, 10 10, 0 10, 0 0)").geodesicLength()
        assertClose(perimeter, holes.geodesicLength(), "the perimeter, without the holes", relative = 1e-15)
    }

    @Test
    fun acrossTheAntimeridian() {
        val fiji = GeodesicCases.areas.first { it.name == "Fiji, across the antimeridian" }
        val past180 = GeodesicCases.areas.first { it.name == "Fiji, longitudes past 180" }
        assertEquals(wkt.read(fiji.wkt).geodesicArea(), wkt.read(past180.wkt).geodesicArea())
        assertEquals(wkt.read(fiji.wkt).geodesicLength(), wkt.read(past180.wkt).geodesicLength())
        // about 120 000 km², not the rest of the Earth
        assertTrue(wkt.read(fiji.wkt).geodesicArea() in 1e11..2e11)
    }

    @Test
    fun independentlyOfGeographicLib() {
        // on a sphere, an octant: a quarter of a hemisphere, its sides quarters of great circles
        val r = 6371008.8
        val sphere = Ellipsoid(r, 0.0)
        val octant = wkt.read("POLYGON ((0 0, 90 0, 0 90, 0 0))")
        assertClose(4 * PI * r * r / 8, octant.geodesicArea(sphere), "the octant", relative = 1e-14)
        assertClose(3 * PI * r / 2, octant.geodesicLength(sphere), "the sides of the octant", relative = 1e-14)
        // on WGS84, a hemisphere: half the area of the ellipsoid, 2 pi c^2 (c the authalic radius)
        val a = Ellipsoid.WGS84.a
        val f = Ellipsoid.WGS84.f
        val b = a * (1 - f)
        val e = sqrt(f * (2 - f))
        val c2 = (a * a + b * b * atanh(e) / e) / 2
        val north = wkt.read("POLYGON ((0 0, 90 0, 180 0, -90 0, 0 0))")
        assertClose(2 * PI * c2, north.geodesicArea(), "the northern hemisphere", relative = 1e-14)
        // the equator, and a meridian from pole to pole (the quarter meridian: 10 001 965.729 m)
        assertClose(2 * PI * a, north.geodesicLength(), "the equator", relative = 1e-15)
        assertClose(2 * 10001965.729, wkt.read("LINESTRING (0 -90, 0 90)").geodesicLength(), "a meridian", relative = 1e-10)
    }

    private fun atanh(x: Double) = 0.5 * kotlin.math.ln((1 + x) / (1 - x))

    @Test
    fun noAreaWithoutPolygons() {
        for (text in listOf("POINT (1 2)", "MULTIPOINT ((1 2), (3 4))", "LINESTRING (0 0, 1 1, 1 0)", "LINEARRING (0 0, 1 0, 1 1, 0 0)", "POLYGON EMPTY", "GEOMETRYCOLLECTION EMPTY")) {
            assertEquals(0.0, wkt.read(text).geodesicArea(), text)
        }
        assertEquals(0.0, wkt.read("POINT (1 2)").geodesicLength())
    }

    @Test
    fun otherEllipsoids() {
        val swiss = wkt.read("POLYGON ((5.9 45.8, 10.5 45.8, 10.5 47.8, 5.9 47.8, 5.9 45.8))")
        // GRS80 differs from WGS84 by 0.1 mm in the semi-minor axis
        assertClose(swiss.geodesicArea(), swiss.geodesicArea(Ellipsoid.GRS80), "GRS80", relative = 1e-8)
        assertFailsWith<IllegalArgumentException> { Ellipsoid(0.0, 0.0) }
        assertFailsWith<IllegalArgumentException> { Ellipsoid(6378137.0, 1.0) }
    }

    @Test
    fun areaColumns() {
        val df = columnStoreOf(
            "name" to dataColumnOf("box", "point", "none"),
            "geometry" to dataColumnOf(Geometry::class, listOf(wkt.read("POLYGON ((5.9 45.8, 10.5 45.8, 10.5 47.8, 5.9 47.8, 5.9 45.8))"), wkt.read("POINT (7.44 46.95)"), null)),
        )
        val areas = df.area("geometry", "area")
        val box = wkt.read("POLYGON ((5.9 45.8, 10.5 45.8, 10.5 47.8, 5.9 47.8, 5.9 45.8))")
        assertEquals(box.geodesicArea(), areas.getValueAt(0, "area"))
        assertEquals(0.0, areas.getValueAt(1, "area"))
        assertNull(areas.getValueAt(2, "area"))
        assertEquals(listOf("name", "geometry", "area"), areas.columns().toList())
        // in the plane of the coordinates: square degrees
        val planar = df.area("geometry", "area", geodesic = false)
        assertEquals(4.6 * 2.0, planar.getValueAt(0, "area") as Double, 1e-12)
        assertNull(planar.getValueAt(2, "area"))
        // on another ellipsoid
        assertEquals(box.geodesicArea(Ellipsoid.GRS80), df.area("geometry", "area", ellipsoid = Ellipsoid.GRS80).getValueAt(0, "area"))
    }
}
