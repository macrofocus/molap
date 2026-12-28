/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.io.WKTReader
import org.molap.geometry.CoordinateSystem
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Reprojection: the coordinates PROJ 9.8 (pyproj 3.8) gives, from the same definitions and datum shifts. */
class ReprojectTest {
    /** A longitude and latitude, the EPSG code it is projected into, and the coordinates PROJ gives. */
    private val cases = listOf(
        doubleArrayOf(7.43863, 46.95108, 2056.0, 2599999.8163, 1199999.6930),
        doubleArrayOf(7.43863, 46.95108, 21781.0, 599999.8163, 199999.6930),
        doubleArrayOf(7.43863, 46.95108, 3857.0, 828064.5038, 5934092.7357),
        doubleArrayOf(-0.1276, 51.5072, 27700.0, 530043.1950, 180358.2086),
        doubleArrayOf(-0.1276, 51.5072, 32630.0, 699330.9839, 5710142.0666),
        doubleArrayOf(-0.1276, 51.5072, 3857.0, -14204.3670, 6711506.7054),
        doubleArrayOf(-0.1276, 51.5072, 3395.0, -14204.3670, 6678042.0226),
        doubleArrayOf(2.3522, 48.8566, 2154.0, 652469.0227, 6862035.2594),
        doubleArrayOf(2.3522, 48.8566, 3035.0, 3760771.8648, 2889484.8019),
        doubleArrayOf(4.9041, 52.3676, 28992.0, 122096.8092, 486744.8612),
        doubleArrayOf(4.9041, 52.3676, 25831.0, 629638.0387, 5803631.2300),
        doubleArrayOf(13.405, 52.52, 31468.0, 4595471.6850, 5821692.3673),
        doubleArrayOf(13.405, 52.52, 25833.0, 391779.2593, 5820072.1591),
        doubleArrayOf(8.6821, 50.1109, 31467.0, 3477334.8112, 5552790.7531),
        doubleArrayOf(6.0, 51.0, 31466.0, 2500042.0031, 5651646.4186),
        doubleArrayOf(14.5, 51.0, 31469.0, 5465037.6693, 5651759.6819),
        doubleArrayOf(-104.99, 39.74, 5070.0, -762375.2148, 1893930.4396),
        doubleArrayOf(-104.99, 39.74, 32613.0, 500856.8256, 4398900.4586),
        doubleArrayOf(151.21, -33.87, 32756.0, 334435.7061, 6250816.3978),
    )

    @Test
    fun projectsAsProj() {
        for (c in cases) {
            val system = CoordinateSystem.epsg(c[2].toInt())
            val xy = system.fromWgs84(c[0], c[1])
            assertEquals(c[3], xy[0], 0.002, "x of ${c[0]}, ${c[1]} in EPSG:${c[2].toInt()}")
            assertEquals(c[4], xy[1], 0.002, "y of ${c[0]}, ${c[1]} in EPSG:${c[2].toInt()}")
            // and back, within a millimeter or two: through another datum, the heights are left out (as PROJ in 2D)
            val lonLat = system.toWgs84(xy[0], xy[1])
            assertEquals(c[0], lonLat[0], 3e-8, "longitude back from EPSG:${c[2].toInt()}")
            assertEquals(c[1], lonLat[1], 3e-8, "latitude back from EPSG:${c[2].toInt()}")
        }
    }

    @Test
    fun betweenProjectedSystems() {
        val lv95 = CoordinateSystem.epsg(2056)
        val xy = lv95.transform(2600000.0, 1200000.0, CoordinateSystem.epsg(21781))
        assertEquals(600000.0, xy[0], 1e-6)
        assertEquals(200000.0, xy[1], 1e-6)
        val web = CoordinateSystem.epsg(27700).transform(530000.0, 180000.0, CoordinateSystem.epsg(3857))
        assertEquals(-14288.2953, web[0], 0.002)
        assertEquals(6710932.7634, web[1], 0.002)
        val utm = lv95.transform(2683000.0, 1248000.0, CoordinateSystem.epsg(32632))
        assertEquals(465101.0621, utm[0], 0.002)
        assertEquals(5247231.2242, utm[1], 0.002)
    }

    @Test
    fun roundTripsOverTheGrids() {
        // every projection forward and back, over the extent of its grid: within a tenth of a millimeter without a
        // shift of datum (Krüger's series to n⁴ at the edges of a UTM zone), within a few millimeters with one (the
        // heights left out)
        for ((code, lon, lat) in listOf(
            Triple(2056, 6.0..10.5, 45.8..47.8), Triple(27700, -7.0..1.7, 50.0..58.5), Triple(2154, -4.5..8.0, 42.5..51.0),
            Triple(3035, -10.0..30.0, 35.0..70.0), Triple(28992, 3.3..7.2, 50.8..53.5), Triple(5070, -124.0..-67.0, 25.0..49.0),
            Triple(3857, -179.0..179.0, -80.0..80.0), Triple(32633, 12.0..18.0, 0.0..84.0),
        )) {
            val system = CoordinateSystem.epsg(code)
            for (i in 0..10) for (j in 0..10) {
                val x = lon.start + (lon.endInclusive - lon.start) * i / 10
                val y = lat.start + (lat.endInclusive - lat.start) * j / 10
                val xy = system.fromWgs84(x, y)
                val back = system.toWgs84(xy[0], xy[1])
                val tolerance = if (code in listOf(2056, 27700, 28992)) 1e-7 else 1e-9
                assertTrue(abs(back[0] - x) < tolerance && abs(back[1] - y) < tolerance, "EPSG:$code at $x, $y came back as ${back.toList()}")
            }
        }
    }

    @Test
    fun parsesDefinitions() {
        assertEquals("CH1903+ / LV95", CoordinateSystem.of("EPSG:2056").name)
        assertEquals("WGS 84 / UTM zone 56S", CoordinateSystem.of("epsg:32756").name)
        assertEquals("ETRS89 / UTM zone 33N", CoordinateSystem.epsg(25833).name)
        assertTrue(CoordinateSystem.of("EPSG:4326").isWgs84)
        assertTrue(CoordinateSystem.of("""GEOGCS["WGS 84",DATUM["WGS_1984",SPHEROID["WGS 84",6378137,298.257223563]],PRIMEM["Greenwich",0],UNIT["degree",0.0174532925199433]]""").isWgs84)
        assertFailsWith<IllegalArgumentException> { CoordinateSystem.epsg(9999) }
        assertFailsWith<IllegalArgumentException> { CoordinateSystem.of("not a system") }
    }

    // ---- on data frames

    private val wkt = WKTReader()

    @Test
    fun reprojectsGeometryColumns() {
        val df = columnStoreOf(
            "name" to dataColumnOf("Bern", "line", "none"),
            "geometry" to dataColumnOf(Geometry::class, listOf(wkt.read("POINT (7.43863 46.95108)"), wkt.read("LINESTRING (7.43863 46.95108, 8.5417 47.3769)"), null)),
        )
        val lv95 = df.toCrs("geometry", "EPSG:2056")
        val bern = lv95.getValueAt(0, "geometry") as Geometry
        assertEquals(2599999.8163, bern.coordinate!!.x, 0.002)
        assertEquals(1199999.6930, bern.coordinate!!.y, 0.002)
        assertEquals(2, (lv95.getValueAt(1, "geometry") as Geometry).numPoints)
        assertNull(lv95.getValueAt(2, "geometry"))
        // the source untouched, and back to where it was
        assertEquals(7.43863, (df.getValueAt(0, "geometry") as Geometry).coordinate!!.x)
        val back = lv95.toCrs("geometry", to = CoordinateSystem.WGS84_DEGREES, from = CoordinateSystem.epsg(2056), into = "wgs84")
        assertEquals(listOf("name", "geometry", "wgs84"), back.columns().toList())
        val line = back.getValueAt(1, "wgs84") as Geometry
        assertTrue(line.equalsExact(wkt.read("LINESTRING (7.43863 46.95108, 8.5417 47.3769)"), 1e-7))
    }

    @Test
    fun followsTheChangesOfItsSource() {
        val editable = MutableColumnStoreDataFrame(columnStoreOf("geometry" to dataColumnOf(Geometry::class, listOf(wkt.read("POINT (7.43863 46.95108)")))))
        val web = editable.toCrs("geometry", "EPSG:3857")
        assertEquals(828064.5038, (web.getValueAt(0, "geometry") as Geometry).coordinate!!.x, 0.002)
        editable.setValueAt(0, "geometry", wkt.read("POINT (-0.1276 51.5072)"))
        assertEquals(-14204.3670, (web.getValueAt(0, "geometry") as Geometry).coordinate!!.x, 0.002)
        assertEquals(6711506.7054, (web.getValueAt(0, "geometry") as Geometry).coordinate!!.y, 0.002)
    }

    @Test
    fun rejectsWhatCannotBeReprojected() {
        val df = columnStoreOf("geometry" to dataColumnOf(Geometry::class, listOf(wkt.read("POINT (0 0)"))))
        val robinson = CoordinateSystem.parse(
            """PROJCS["World_Robinson",GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]],PROJECTION["Robinson"],PARAMETER["Central_Meridian",0.0],UNIT["Meter",1.0]]""",
        )!!
        assertFailsWith<IllegalArgumentException> { df.toCrs("geometry", robinson) }
        assertFailsWith<IllegalArgumentException> { df.toCrs("missing", "EPSG:2056") }
    }
}
