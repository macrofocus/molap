/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import kotlin.math.abs

/**
 * A grid of heights, as PROJ's vertical grids ([CoordinateSystem.withGeoid]):
 * - a [GEOID][Kind.GEOID] model (TYPE VERTICAL_OFFSET_GEOGRAPHIC_TO_VERTICAL, or a .gtx file): the height N of the
 *   geoid above the ellipsoid, so that the ellipsoidal height of a point is its height above the geoid plus N, h = H + N
 *   (us_nga_egm96_15.tif, ch_swisstopo_chgeo2004_ETRS89_LHN95.tif, us_noaa_g2018u0.tif, …);
 * - an [OFFSET][Kind.OFFSET] between two vertical datums (TYPE VERTICAL_OFFSET_VERTICAL_TO_VERTICAL): the height of a
 *   point in the target datum is its height in the source datum plus the offset.
 *
 * Read from the bytes of a GeoTIFF of PROJ (the TIFFs [GeoTiffGrid] reads, a band of the height in metres) or of a GTX
 * file ([parse] tells them apart), the heights interpolated bilinearly between the nodes of the finest sub-grid holding
 * a point, NaN outside the grid or next to a node without a value; longitudes taken modulo 360 for the global grids.
 *
 * @author Luc Girardin
 */
class VerticalGrid private constructor(
    private val grids: List<GeoRaster>,
    /** Whether the grid gives the heights of a geoid or offsets between vertical datums. */
    val kind: Kind,
    /** The metadata of the first image of a GeoTIFF (grid_name, area_of_use, TYPE…); empty for GTX. */
    val metadata: Map<String, String>,
    /**
     * The EPSG code of the geographic CRS of the grid, whose longitudes and latitudes it is read at and whose
     * ellipsoid the heights of a geoid are above (GeographicTypeGeoKey: 4326 for EGM96, 4258 for chgeo2004); null when
     * the file does not say (GTX): the datum of the system that uses it.
     */
    val geographicCrs: Int?,
) {
    /** What the values of the grid are: the heights of a geoid, or the offsets between two vertical datums. */
    enum class Kind { GEOID, OFFSET }

    /** The number of sub-grids. */
    val subGridCount: Int get() = grids.size

    /** The height (metres) of the grid at the [longitude] and [latitude] (degrees), NaN where it has none. */
    fun value(longitude: Double, latitude: Double): Double {
        val v = DoubleArray(1)
        GeoRaster.valuesAt(grids, longitude, latitude, v)
        return v[0]
    }

    override fun toString(): String = "Vertical grid ${metadata["grid_name"] ?: ""} ($kind, ${grids.size} sub-grids)".replace("  ", " ")

    companion object {
        /** The grid of the bytes of a GeoTIFF of PROJ or of a GTX file. */
        fun parse(bytes: ByteArray): VerticalGrid {
            val tiff = bytes.size >= 4 && ((bytes[0] == 'I'.code.toByte() && bytes[1] == 'I'.code.toByte()) || (bytes[0] == 'M'.code.toByte() && bytes[1] == 'M'.code.toByte()))
            return if (tiff) parseGeoTiff(bytes) else parseGtx(bytes)
        }

        private const val GEOID = "VERTICAL_OFFSET_GEOGRAPHIC_TO_VERTICAL"
        private const val OFFSET = "VERTICAL_OFFSET_VERTICAL_TO_VERTICAL"

        /** The grid of a GeoTIFF of PROJ of TYPE VERTICAL_OFFSET_GEOGRAPHIC_TO_VERTICAL or VERTICAL_OFFSET_VERTICAL_TO_VERTICAL. */
        fun parseGeoTiff(bytes: ByteArray): VerticalGrid {
            // the band of the height: geoid_undulation or vertical_offset as the TYPE says, the first by default
            val geoid = GeoRaster.readGeoTiff(bytes, setOf(GEOID, OFFSET), listOf("geoid_undulation"), ::metres)
            val read = if (geoid.type == GEOID) geoid else GeoRaster.readGeoTiff(bytes, setOf(OFFSET), listOf("vertical_offset"), ::metres)
            return VerticalGrid(read.rasters, if (read.type == GEOID) Kind.GEOID else Kind.OFFSET, read.metadata, read.geographicCrs)
        }

        private fun metres(unit: String?): Double? = if (unit == null || unit in setOf("metre", "metres", "meter", "meters", "m")) 1.0 else null

        /**
         * The geoid of a GTX file (NOAA's format, PROJ's before GeoTIFF): a header of 40 bytes, big-endian (the latitude
         * and longitude of the south-west node, the spacings in latitude and longitude, in degrees, then the numbers of
         * rows and columns), then the heights in metres (Float32), row by row from the south, -88.8888 for none.
         */
        fun parseGtx(bytes: ByteArray): VerticalGrid {
            require(bytes.size >= 40) { "Not a GTX file: ${bytes.size} bytes" }
            fun long(at: Int): Long { var v = 0L; for (k in 0 until 8) v = (v shl 8) or (bytes[at + k].toLong() and 0xFF); return v }
            fun int(at: Int): Int { var v = 0; for (k in 0 until 4) v = (v shl 8) or (bytes[at + k].toInt() and 0xFF); return v }
            val south = Double.fromBits(long(0))
            var west = Double.fromBits(long(8))
            val latitudeStep = Double.fromBits(long(16))
            val longitudeStep = Double.fromBits(long(24))
            val rows = int(32)
            val columns = int(36)
            require(rows > 0 && columns > 0 && latitudeStep > 0 && longitudeStep > 0 && south in -90.0..90.0) { "Not a GTX file: a header of $rows × $columns" }
            require(40L + 4L * rows * columns <= bytes.size) { "The GTX file ends within its heights: $rows × $columns" }
            if (west >= 180) west -= 360
            // rows from the south in the file, from the north in the raster
            val values = FloatArray(rows * columns) { i ->
                val row = rows - 1 - i / columns
                val v = Float.fromBits(int(40 + 4 * (row * columns + i % columns)))
                if (abs(v + 88.8888f) < 1e-3f) Float.NaN else v
            }
            val north = south + (rows - 1) * latitudeStep
            return VerticalGrid(listOf(GeoRaster(west, north, longitudeStep, latitudeStep, columns, rows, arrayOf(values))), Kind.GEOID, emptyMap(), null)
        }
    }
}
