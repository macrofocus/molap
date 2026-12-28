/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Equal Earth (EPSG:8857 to 8859) against PROJ: the coordinates that pyproj 3.8.0 (PROJ 9.8.1) gives the points
 * (`Transformer.from_crs(4326, code, always_xy=True)`), within a millimetre, and back within 1e-8°.
 */
class EqualEarthTest {
    private val points = listOf(
        10.0 to 50.0, -25.5 to 64.1, 139.7 to 35.7, -70.0 to -33.4, 179.9 to 89.0, 0.0 to 0.0,
        -179.99 to -89.9, 180.0 to 0.0, -120.0 to 45.0, 150.0 to -80.0,
    )

    private val greenwich = listOf(
        791039.373051 to 5985837.899110, -1766677.359808 to 7261612.621825, 12173342.699298 to 4433166.343939,
        -6174212.186515 to -4166088.048394, 10215300.123096 to 8391009.942477, 0.0 to 0.0,
        -10215952.268665 to -8392908.417201, 17243959.062217 to 0.0, -9861649.832664 to 5466867.760214,
        8870757.122939 to -8205603.096488,
    )

    private val americas = listOf(
        7910393.730509 to 5985837.899110, 4468654.498339 to 7261612.621825, -11354234.457541 to 4433166.343939,
        1764060.624719 to -4166088.048394, -5116167.543585 to 8391009.942477, 8621979.531108 to 0.0,
        -5107692.342114 to -8392908.417201, -8621979.531108 to 0.0, -2465412.458166 to 5466867.760214,
        -7096605.698352 to -8205603.096488,
    )

    private val asiaPacific = listOf(
        -11074551.222713 to 5985837.899110, -12158897.123388 to 7261612.621825, -897533.498946 to 4433166.343939,
        12348424.373031 to -4166088.048394, 1697818.086051 to 8391009.942477, -14369965.885181 to 0.0,
        1703320.893287 to -8392908.417201, 2873993.177036 to 0.0, 7396237.374498 to 5466867.760214,
        0.0 to -8205603.096488,
    )

    private fun check(system: CoordinateSystem, expected: List<Pair<Double, Double>>) {
        assertTrue(system.isSupported, system.unsupported)
        val out = DoubleArray(2)
        val back = DoubleArray(2)
        for ((p, e) in points.zip(expected)) {
            system.fromWgs84(p.first, p.second, out)
            assertTrue(abs(out[0] - e.first) <= 1e-3 && abs(out[1] - e.second) <= 1e-3, "${system.name} $p: (${out[0]}, ${out[1]}) instead of $e")
            system.toWgs84(out[0], out[1], back)
            // The antimeridian comes back as either of its longitudes
            val dLongitude = abs(back[0] - p.first).let { if (abs(p.first) == 180.0) minOf(it, abs(it - 360)) else it }
            assertTrue(dLongitude < 1e-8 && abs(back[1] - p.second) < 1e-8, "${system.name} $p: back to (${back[0]}, ${back[1]})")
        }
    }

    @Test
    fun greenwich() = check(CoordinateSystem.epsg(8857), greenwich)

    @Test
    fun americas() = check(CoordinateSystem.epsg(8858), americas)

    @Test
    fun asiaPacific() = check(CoordinateSystem.epsg(8859), asiaPacific)

    @Test
    fun names() {
        assertEquals("WGS 84 / Equal Earth Greenwich", CoordinateSystem.of("EPSG:8857").name)
        assertTrue(!CoordinateSystem.epsg(8857).isGeographic)
    }

    /** ESRI's well-known text (`CRS.from_epsg(8857).to_wkt("WKT1_ESRI")`), as in a .prj file. */
    @Test
    fun esriText() {
        val system = CoordinateSystem.parse(
            """PROJCS["WGS_1984_Equal_Earth_Greenwich",GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]],PROJECTION["Equal_Earth"],PARAMETER["False_Easting",0.0],PARAMETER["False_Northing",0.0],PARAMETER["Central_Meridian",0.0],UNIT["Meter",1.0]]""",
        )
        check(assertNotNull(system), greenwich)
    }

    /** The PROJJSON of EPSG:8858 without its identifier (as pyproj writes it, the members of the ensemble cut to one). */
    @Test
    fun projJson() {
        val system = CoordinateSystem.ofProjJson(
            """{"type":"ProjectedCRS","name":"WGS 84 / Equal Earth Americas","base_crs":{"type":"GeographicCRS","name":"WGS 84","datum_ensemble":{"name":"World Geodetic System 1984 ensemble","members":[{"name":"World Geodetic System 1984 (G2296)","id":{"authority":"EPSG","code":1383}}],"ellipsoid":{"name":"WGS 84","semi_major_axis":6378137,"inverse_flattening":298.257223563},"accuracy":"2.0","id":{"authority":"EPSG","code":6326}},"coordinate_system":{"subtype":"ellipsoidal","axis":[{"name":"Geodetic latitude","abbreviation":"Lat","direction":"north","unit":"degree"},{"name":"Geodetic longitude","abbreviation":"Lon","direction":"east","unit":"degree"}]}},"conversion":{"name":"Equal Earth Americas","method":{"name":"Equal Earth","id":{"authority":"EPSG","code":1078}},"parameters":[{"name":"Longitude of natural origin","value":-90,"unit":"degree","id":{"authority":"EPSG","code":8802}},{"name":"False easting","value":0,"unit":"metre","id":{"authority":"EPSG","code":8806}},{"name":"False northing","value":0,"unit":"metre","id":{"authority":"EPSG","code":8807}}]},"coordinate_system":{"subtype":"Cartesian","axis":[{"name":"Easting","abbreviation":"E","direction":"east","unit":"metre"},{"name":"Northing","abbreviation":"N","direction":"north","unit":"metre"}]}}""",
        )
        check(assertNotNull(system), americas)
    }

    /** Between two of its systems, and from another projection. */
    @Test
    fun transform() {
        val out = CoordinateSystem.epsg(8857).transform(791039.373051, 5985837.899110, CoordinateSystem.epsg(8859))
        assertEquals(-11074551.222713, out[0], 1e-3)
        assertEquals(5985837.899110, out[1], 1e-3)
    }
}
