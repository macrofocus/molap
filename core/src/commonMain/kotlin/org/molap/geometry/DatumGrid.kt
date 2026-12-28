/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import kotlin.math.abs

/**
 * A grid of the shifts of latitude and longitude from one datum to another, as PROJ's horizontal grids: an NTv2 file
 * ([Ntv2Grid]) or a GeoTIFF of PROJ ([GeoTiffGrid]), for [CoordinateSystem.withGrid].
 *
 * @author Luc Girardin
 */
interface DatumGrid {
    /** Whether the [longitude] and [latitude] (degrees, longitudes positive east) are within the grid. */
    fun contains(longitude: Double, latitude: Double): Boolean

    /**
     * The [longitude] and [latitude] (degrees) of the datum the grid shifts from, shifted to the datum it shifts to, in
     * [result]; false (and [result] untouched) outside the grid.
     */
    fun forward(longitude: Double, latitude: Double, result: DoubleArray): Boolean

    /**
     * The [longitude] and [latitude] (degrees) of the datum the grid shifts from that [forward] takes to the given ones,
     * by iteration (as PROJ); false outside the grid.
     */
    fun inverse(longitude: Double, latitude: Double, result: DoubleArray): Boolean {
        var lon = longitude
        var lat = latitude
        val shifted = DoubleArray(2)
        for (iteration in 0 until 20) {
            if (!forward(lon, lat, shifted)) {
                if (iteration == 0) return false
                break
            }
            val dLon = shifted[0] - longitude
            val dLat = shifted[1] - latitude
            lon -= dLon
            lat -= dLat
            if (abs(dLon) < 1e-12 && abs(dLat) < 1e-12) break
        }
        result[0] = lon
        result[1] = lat
        return true
    }
}

/** The bilinear interpolation of the values [s] at the four nodes of a cell (n1 n2 below, n3 n4 above), at [x], [y] in it. */
internal fun bilinear(s: FloatArray, n1: Int, n2: Int, n3: Int, n4: Int, x: Double, y: Double): Double {
    val a0 = s[n1].toDouble()
    val a1 = s[n2] - a0
    val a2 = s[n3] - a0
    val a3 = a0 + s[n4] - s[n2] - s[n3]
    return a0 + a1 * x + a2 * y + a3 * x * y
}
