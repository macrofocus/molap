/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

/**
 * An ellipsoid of revolution, for the geodesic measures of geometries in longitudes and latitudes ([geodesicArea],
 * [geodesicLength]): its equatorial radius [a] in meters and its flattening [f] = (a − b) / a, 0 for a sphere (negative
 * for a prolate ellipsoid). As pyproj's `Geod(a=…, f=…)`: `Ellipsoid(6378137.0, 1 / 298.257223563)` is [WGS84].
 *
 * @throws IllegalArgumentException if [a] or the polar semi-axis a (1 − f) is not a positive number
 * @author Luc Girardin
 */
data class Ellipsoid(val a: Double, val f: Double) {
    /** The geodesics of the ellipsoid (GeographicLib's constants and series), computed once. */
    internal val geodesic: Geodesic = Geodesic(a, f)

    companion object {
        /** WGS 84 (EPSG:7030), of GPS and of EPSG:4326: a = 6 378 137 m, 1/f = 298.257223563 (pyproj's `ellps="WGS84"`). */
        val WGS84: Ellipsoid = Ellipsoid(6378137.0, 1 / 298.257223563)

        /** GRS 1980 (EPSG:7019), of ETRS89 and NAD83: a = 6 378 137 m, 1/f = 298.257222101 (pyproj's `ellps="GRS80"`). */
        val GRS80: Ellipsoid = Ellipsoid(6378137.0, 1 / 298.257222101)
    }
}
