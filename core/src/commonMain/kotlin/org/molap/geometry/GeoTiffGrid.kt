/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import org.molap.tiff.GdalMetadataItem
import org.molap.tiff.GeoKeys
import org.molap.tiff.TiffImage
import org.molap.tiff.TiffReader
import org.molap.tiff.TiffTags
import kotlin.math.floor

/**
 * A grid of horizontal datum shifts in the GeoTIFF format of PROJ (the .tif files of cdn.proj.org, as
 * ch_swisstopo_CHENyx06_ETRS.tif or uk_os_OSTN15_NTv2_OSGBtoETRS.tif), read from its bytes ([parse]): an image per
 * sub-grid, of TYPE HORIZONTAL_OFFSET (or GEOGRAPHIC_3D_OFFSET, its horizontal part), whose bands latitude_offset and
 * longitude_offset (arc-seconds, or degrees; longitudes positive east unless positive_value says west) give the
 * shifts at nodes of longitudes and latitudes (EPSG:4326 axes in degrees, georeferenced by a tie point and a pixel
 * scale). Between the nodes, the shifts are interpolated bilinearly in the finest sub-grid holding the point, as PROJ.
 *
 * The TIFF is read by [TiffReader] (classic and BigTIFF, tiles or strips, DEFLATE, LZW, PackBits or zstd…); the samples
 * are floats or integers, with the scale and offset of the GDAL metadata.
 *
 * @author Luc Girardin
 */
class GeoTiffGrid private constructor(
    private val grids: List<SubGrid>,
    /** The metadata of the first image (GDAL_METADATA items without a band): grid_name, area_of_use, TYPE… */
    val metadata: Map<String, String>,
) : DatumGrid {
    /** A sub-grid: its first node (west, north, degrees), its spacing (degrees) and its shifts (seconds, east positive). */
    private class SubGrid(
        val west: Double,
        val north: Double,
        val longitudeStep: Double,
        val latitudeStep: Double,
        val columns: Int,
        val rows: Int,
        val latitudeShifts: FloatArray,
        val longitudeShifts: FloatArray,
    ) {
        val east: Double get() = west + (columns - 1) * longitudeStep
        val south: Double get() = north - (rows - 1) * latitudeStep

        fun contains(longitude: Double, latitude: Double): Boolean {
            val epsilon = 1e-9 * latitudeStep
            return longitude >= west - epsilon && longitude <= east + epsilon && latitude >= south - epsilon && latitude <= north + epsilon
        }

        /** The shifts (seconds) at the point (degrees), interpolated in the cell holding it: rows from the south up. */
        fun shift(longitude: Double, latitude: Double, result: DoubleArray) {
            var x = (longitude - west) / longitudeStep
            var y = (latitude - south) / latitudeStep
            val column = floor(x).toInt().coerceIn(0, maxOf(0, columns - 2))
            val rowUp = floor(y).toInt().coerceIn(0, maxOf(0, rows - 2))
            x = if (columns > 1) (x - column).coerceIn(0.0, 1.0) else 0.0
            y = if (rows > 1) (y - rowUp).coerceIn(0.0, 1.0) else 0.0
            // the rows of the image go from the north down
            val below = (rows - 1 - rowUp) * columns + column
            val above = if (rows > 1) below - columns else below
            val right = if (columns > 1) 1 else 0
            result[0] = bilinear(latitudeShifts, below, below + right, above, above + right, x, y)
            result[1] = bilinear(longitudeShifts, below, below + right, above, above + right, x, y)
        }
    }

    /** The number of sub-grids (images). */
    val subGridCount: Int get() = grids.size

    /** The finest sub-grid holding the point, null if none. */
    private fun gridAt(longitude: Double, latitude: Double): SubGrid? =
        grids.filter { it.contains(longitude, latitude) }.minByOrNull { it.longitudeStep * it.latitudeStep }

    override fun contains(longitude: Double, latitude: Double): Boolean = gridAt(longitude, latitude) != null

    override fun forward(longitude: Double, latitude: Double, result: DoubleArray): Boolean {
        val grid = gridAt(longitude, latitude) ?: return false
        val shift = DoubleArray(2)
        grid.shift(longitude, latitude, shift)
        result[0] = longitude + shift[1] / 3600
        result[1] = latitude + shift[0] / 3600
        return true
    }

    override fun toString(): String = "GeoTIFF grid ${metadata["grid_name"] ?: ""} (${grids.size} sub-grids)".replace("  ", " ")

    companion object {
        /** The grid of the bytes of a GeoTIFF of horizontal shifts, as PROJ's. */
        fun parse(bytes: ByteArray): GeoTiffGrid {
            val images = TiffReader.parse(bytes).images
            require(images.isNotEmpty()) { "A TIFF without an image" }
            var metadata: Map<String, String>? = null
            var firstItems: List<GdalMetadataItem>? = null
            val grids = images.map { image ->
                val own = image.gdalMetadata
                if (firstItems == null) {
                    firstItems = own
                    metadata = own.filter { it.sample == null }.associate { it.name to it.value }
                }
                // the bands of the sub-grids after the first described as those of the first unless they say otherwise
                val items = if (own.any { it.sample != null }) own else own + firstItems.filter { it.sample != null }
                subGrid(image, items, metadata!!)
            }
            return GeoTiffGrid(grids, metadata ?: emptyMap())
        }

        private fun subGrid(image: TiffImage, items: List<GdalMetadataItem>, fileMetadata: Map<String, String>): SubGrid {
            val type = gridType(items, fileMetadata) ?: "HORIZONTAL_OFFSET"
            require(type == "HORIZONTAL_OFFSET" || type == "GEOGRAPHIC_3D_OFFSET") { "Not a grid of horizontal shifts: TYPE $type" }
            val width = image.width
            val height = image.height
            val samples = image.samplesPerPixel
            fun band(description: String, default: Int): Int =
                items.firstOrNull { it.role == "description" && it.value == description }?.sample ?: default
            val latitudeBand = band("latitude_offset", 0)
            val longitudeBand = band("longitude_offset", 1)
            require(latitudeBand < samples && longitudeBand < samples) { "The grid has $samples bands, not the shifts of latitude and longitude" }
            fun factor(sample: Int): Double = when (items.firstOrNull { it.sample == sample && it.role == "unittype" }?.value ?: "arc-second") {
                "arc-second", "arc-seconds" -> 1.0
                "degree", "degrees" -> 3600.0
                "radian", "radians" -> 180 / kotlin.math.PI * 3600
                else -> throw IllegalArgumentException("Unknown unit of the shifts of band $sample")
            }
            fun scaleOf(sample: Int) = items.firstOrNull { it.sample == sample && it.role == "scale" }?.value?.toDouble() ?: 1.0
            fun offsetOf(sample: Int) = items.firstOrNull { it.sample == sample && it.role == "offset" }?.value?.toDouble() ?: 0.0
            val west = items.firstOrNull { it.sample == longitudeBand && it.name == "positive_value" }?.value?.lowercase() == "west"

            val bands = image.readNow(intArrayOf(latitudeBand, longitudeBand))
            val latitudeShifts = FloatArray(width * height) { i ->
                ((bands[0][i] * scaleOf(latitudeBand) + offsetOf(latitudeBand)) * factor(latitudeBand)).toFloat()
            }
            val longitudeShifts = FloatArray(width * height) { i ->
                val v = (bands[1][i] * scaleOf(longitudeBand) + offsetOf(longitudeBand)) * factor(longitudeBand)
                (if (west) -v else v).toFloat()
            }

            val (west0, north0, longitudeStep, latitudeStep) = gridNodes(image)
            return SubGrid(west0, north0, longitudeStep, latitudeStep, width, height, latitudeShifts, longitudeShifts)
        }
    }
}

/**
 * The first node (west, north) and the spacing (longitude, latitude) of [image], in degrees, from its tie point and
 * pixel scale: GTRasterTypeGeoKey (1025) 1 PixelIsArea (the default: the tie point at the corner of the pixel, its
 * node at the centre), 2 PixelIsPoint.
 */
internal fun gridNodes(image: TiffImage): DoubleArray {
    val scale = image.doubles(TiffTags.MODEL_PIXEL_SCALE) ?: throw IllegalArgumentException("A grid without ModelPixelScale")
    val tie = image.doubles(TiffTags.MODEL_TIEPOINT) ?: throw IllegalArgumentException("A grid without ModelTiepoint")
    val pixelIsPoint = image.geoKey(GeoKeys.RASTER_TYPE) == 2
    val half = if (pixelIsPoint) 0.0 else 0.5
    return doubleArrayOf(tie[3] + (half - tie[0]) * scale[0], tie[4] - (half - tie[1]) * scale[1], scale[0], scale[1])
}

/** The type of grid of a TIFF image (TYPE of its GDAL metadata [items]), or of the file's [first] image. */
internal fun gridType(items: List<GdalMetadataItem>, first: Map<String, String>): String? =
    items.firstOrNull { it.name == "TYPE" && it.sample == null }?.value ?: first["TYPE"]
