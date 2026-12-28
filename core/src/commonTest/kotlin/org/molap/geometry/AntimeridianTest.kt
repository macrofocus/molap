/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Longitudes -180° and 180° projected as PROJ projects them (its `adjlon`: an angle within π of the central meridian
 * kept as it is): -180° on the west edge of a map about Greenwich and 180° on its east edge, rather than both on one,
 * which drew the borders along the antimeridian (Russia, Fiji, Antarctica) across the whole map. The coordinates of
 * pyproj 3.7.2 (PROJ 9.5.1, `Transformer.from_crs(4326, code, always_xy=True)`), within a millimetre (relatively for
 * the Mercator near the pole).
 */
class AntimeridianTest {
    private val points = listOf(-180.0 to 0.0, 180.0 to 0.0, -180.0 to -89.9, -180.0 to 60.0, -180.0000000000001 to 10.0)

    private fun check(code: Int, vararg expected: Pair<Double, Double>) {
        val system = CoordinateSystem.epsg(code)
        val out = DoubleArray(2)
        for ((p, e) in points.zip(expected)) {
            system.fromWgs84(p.first, p.second, out)
            val tolerance = max(1e-3, 1e-12 * max(abs(e.first), abs(e.second)))
            assertTrue(abs(out[0] - e.first) <= tolerance && abs(out[1] - e.second) <= tolerance, "EPSG:$code $p: (${out[0]}, ${out[1]}) instead of $e")
        }
    }

    @Test
    fun equalEarth() {
        check(
            8857,
            -17243959.062217 to 0.0, 17243959.062217 to 0.0, -10216519.853101 to -8392908.417201,
            -13005231.049039 to 6924035.137553, -17119768.364201 to 1281605.510085,
        )
        // About 90° W and 150° E the antimeridian is within the map: both its longitudes at the same place
        check(
            8858,
            -8621979.531108 to 0.0, -8621979.531108 to 0.0, -5108259.926551 to -8392908.417201,
            -6502615.52452 to 6924035.137553, -8559884.182101 to 1281605.510085,
        )
        check(
            8859,
            2873993.177036 to 0.0, 2873993.177036 to 0.0, 1702753.30885 to -8392908.417201,
            2167538.508173 to 6924035.137553, 2853294.727367 to 1281605.510085,
        )
    }

    @Test
    fun mercator() {
        check(
            3395,
            -20037508.342789 to 0.0, 20037508.342789 to 0.0, -20037508.342789 to -44884542.157175,
            -20037508.342789 to 8362698.548501, -20037508.342789 to 1111475.102852,
        )
        check(
            3857,
            -20037508.342789 to 0.0, 20037508.342789 to 0.0, -20037508.342789 to -44927335.427097,
            -20037508.342789 to 8399737.889818, -20037508.342789 to 1118889.974858,
        )
    }

    @Test
    fun transverseMercator() {
        check(
            32601,
            166021.443081 to 0.0, 166021.443081 to 0.0, 499415.673003 to -9986815.314057,
            332705.178876 to 6655205.483635, 171071.263941 to 1106908.854243,
        )
        check(
            32660,
            833978.556919 to 0.0, 833978.556919 to 0.0, 500584.326997 to -9986815.314057,
            667294.821124 to 6655205.483635, 828928.736059 to 1106908.854243,
        )
    }
}
