/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import org.molap.tiff.GdalMetadataItem
import org.molap.tiff.GeoKeys
import org.molap.tiff.TiffReader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * A grid of values of longitudes and latitudes (a sub-grid of [VerticalGrid] or [VelocityGrid]): its first node (west,
 * north, degrees), its spacing (degrees), and the values of its [bands] at the nodes, row by row from the north (NaN
 * where none), interpolated bilinearly between them; round the Earth when its columns cover 360°.
 *
 * @author Luc Girardin
 */
internal class GeoRaster(
    val west: Double,
    val north: Double,
    val longitudeStep: Double,
    val latitudeStep: Double,
    val columns: Int,
    val rows: Int,
    val bands: Array<FloatArray>,
) {
    val east: Double get() = west + (columns - 1) * longitudeStep
    val south: Double get() = north - (rows - 1) * latitudeStep

    /** Whether the grid goes round the Earth (its last column a step west of its first, as EGM96's). */
    val global: Boolean get() = abs(columns * longitudeStep - 360) < longitudeStep / 2

    /** The longitude within the grid, a turn away if need be; NaN if it is not. */
    fun longitudeIn(longitude: Double, latitude: Double): Double {
        val epsilon = 1e-9 * latitudeStep
        if (latitude < south - epsilon || latitude > north + epsilon) return Double.NaN
        if (global) return west + (longitude - west).mod(360.0)
        for (turn in doubleArrayOf(0.0, 360.0, -360.0)) {
            val l = longitude + turn
            if (l >= west - epsilon && l <= east + epsilon) return l
        }
        return Double.NaN
    }

    /**
     * The values of the bands at the point (a longitude within the grid, [longitudeIn]), in [result]; with
     * [geocentric], the indices of an east and a north band, those two interpolated as geocentric vectors (as PROJ's
     * geocentric_bilinear: the offsets of each node turned into a geocentric vector by the directions east and north
     * there, the vectors interpolated bilinearly, and the result turned back east and north at the point).
     */
    fun values(longitude: Double, latitude: Double, result: DoubleArray, geocentric: IntArray? = null) {
        var x = (longitude - west) / longitudeStep
        var y = (latitude - south) / latitudeStep
        // round the Earth, the cell east of the last column ends on the first
        val column = if (global) floor(x).toInt().coerceIn(0, columns - 1) else floor(x).toInt().coerceIn(0, maxOf(0, columns - 2))
        val rowUp = floor(y).toInt().coerceIn(0, maxOf(0, rows - 2))
        x = if (columns > 1) (x - column).coerceIn(0.0, 1.0) else 0.0
        y = if (rows > 1) (y - rowUp).coerceIn(0.0, 1.0) else 0.0
        val rowBelow = (rows - 1 - rowUp) * columns
        val rowAbove = if (rows > 1) rowBelow - columns else rowBelow
        val next = if (columns == 1) column else if (column + 1 < columns) column + 1 else 0
        for (b in bands.indices) result[b] = bilinear(bands[b], rowBelow + column, rowBelow + next, rowAbove + column, rowAbove + next, x, y)
        if (geocentric != null) {
            val east = bands[geocentric[0]]
            val north = bands[geocentric[1]]
            // the nodes: below (south) and above, west (column) and east (column + 1)
            val nodes = intArrayOf(rowBelow + column, rowBelow + next, rowAbove + column, rowAbove + next)
            val weights = doubleArrayOf((1 - x) * (1 - y), x * (1 - y), (1 - x) * y, x * y)
            val lambdaWest = (west + column * longitudeStep) * RADIANS
            val lambdaEast = lambdaWest + (if (columns > 1) longitudeStep * RADIANS else 0.0)
            val phiBelow = (south + rowUp * latitudeStep) * RADIANS
            val phiAbove = phiBelow + (if (rows > 1) latitudeStep * RADIANS else 0.0)
            var dx = 0.0; var dy = 0.0; var dz = 0.0
            for (k in 0 until 4) {
                val e = east[nodes[k]].toDouble()
                val n = north[nodes[k]].toDouble()
                val lambda = if (k % 2 == 0) lambdaWest else lambdaEast
                val phi = if (k < 2) phiBelow else phiAbove
                val sinLambda = sin(lambda); val cosLambda = cos(lambda)
                val sinPhi = sin(phi); val cosPhi = cos(phi)
                dx += weights[k] * (-e * sinLambda - n * sinPhi * cosLambda)
                dy += weights[k] * (e * cosLambda - n * sinPhi * sinLambda)
                dz += weights[k] * (n * cosPhi)
            }
            val lambda = longitude * RADIANS
            val phi = latitude * RADIANS
            result[geocentric[0]] = -sin(lambda) * dx + cos(lambda) * dy
            result[geocentric[1]] = -sin(phi) * cos(lambda) * dx - sin(phi) * sin(lambda) * dy + cos(phi) * dz
        }
    }

    companion object {
        private const val RADIANS = kotlin.math.PI / 180

        /**
         * The values of [rasters] at the point, in the finest raster holding it, in [result]; false (and NaN in
         * [result]) outside them all.
         */
        fun valuesAt(rasters: List<GeoRaster>, longitude: Double, latitude: Double, result: DoubleArray, geocentric: IntArray? = null): Boolean {
            var best: GeoRaster? = null
            var at = Double.NaN
            for (g in rasters) {
                val l = g.longitudeIn(longitude, latitude)
                if (!l.isNaN() && (best == null || g.longitudeStep * g.latitudeStep < best.longitudeStep * best.latitudeStep)) {
                    best = g
                    at = l
                }
            }
            if (best == null) {
                result.fill(Double.NaN)
                return false
            }
            best.values(at, latitude, result, geocentric)
            return true
        }

        /**
         * The rasters of the images of a GeoTIFF of PROJ whose [types] (TYPE of its GDAL metadata) are among those
         * accepted, the bands described as [descriptions] (in that order, the first ones by default when not
         * described), their values in the unit [factor] gives as a multiple of the unit of the result, null when it is
         * not one; also the TYPE, the metadata of the file and its geographic CRS (GeographicTypeGeoKey).
         */
        fun readGeoTiff(
            bytes: ByteArray,
            types: Set<String>,
            descriptions: List<String>,
            factor: (unit: String?) -> Double?,
        ): Read {
            val images = TiffReader.parse(bytes).images
            require(images.isNotEmpty()) { "A TIFF without an image" }
            var first: Map<String, String>? = null
            var firstItems: List<GdalMetadataItem>? = null
            var type: String? = null
            var crs: Int? = null
            val rasters = images.map { image ->
                val own = image.gdalMetadata
                if (firstItems == null) {
                    firstItems = own
                    first = own.filter { it.sample == null }.associate { it.name to it.value }
                }
                val items = if (own.any { it.sample != null }) own else own + firstItems.filter { it.sample != null }
                val t = gridType(items, first!!) ?: throw IllegalArgumentException("A grid without its TYPE")
                require(t in types) { "Not a grid of ${types.joinToString(" or ")}: TYPE $t" }
                require(type == null || type == t) { "A grid of both $type and $t" }
                type = t
                val width = image.width
                val height = image.height
                val samples = image.samplesPerPixel
                val wanted = IntArray(descriptions.size) { d ->
                    items.firstOrNull { it.role == "description" && it.value == descriptions[d] }?.sample ?: d
                }
                require(wanted.all { it < samples }) { "The grid has $samples bands, not its ${descriptions.joinToString()}" }
                val noData = image.noData
                val raw = image.readNow(wanted)
                val bands = Array(wanted.size) { d ->
                    val b = wanted[d]
                    val unit = items.firstOrNull { it.sample == b && it.role == "unittype" }?.value
                    val f = factor(unit) ?: throw IllegalArgumentException("Values of ${descriptions[d]} in $unit")
                    val scale = items.firstOrNull { it.sample == b && it.role == "scale" }?.value?.toDouble() ?: 1.0
                    val offset = items.firstOrNull { it.sample == b && it.role == "offset" }?.value?.toDouble() ?: 0.0
                    FloatArray(width * height) { i ->
                        val v = raw[d][i]
                        if (v.isNaN() || (noData != null && (v == noData || abs(v - noData) < 1e-6 * maxOf(1.0, abs(noData))))) Float.NaN
                        else ((v * scale + offset) * f).toFloat()
                    }
                }
                val (west, north, longitudeStep, latitudeStep) = gridNodes(image)
                if (crs == null) crs = image.geoKey(GeoKeys.GEOGRAPHIC_TYPE)
                GeoRaster(west, north, longitudeStep, latitudeStep, width, height, bands)
            }
            return Read(rasters, type!!, first ?: emptyMap(), crs)
        }
    }

    /**
     * The grids read from a file, with their [type], the metadata of the first and the EPSG code of their geographic
     * system, null if the file does not say.
     */
    class Read(val rasters: List<GeoRaster>, val type: String, val metadata: Map<String, String>, val geographicCrs: Int?)
}
