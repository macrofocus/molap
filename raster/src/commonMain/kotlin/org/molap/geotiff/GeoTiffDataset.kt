/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.geotiff

import org.molap.array.ArrayDataset
import org.molap.array.ArraySlice
import org.molap.array.ArrayVariable
import org.molap.io.RandomAccessSource
import org.molap.tiff.GeoKeys
import org.molap.tiff.TiffImage
import org.molap.tiff.TiffReader
import org.molap.tiff.TiffTags
import org.molap.tiff.UnsupportedTiffException
import org.molap.geometry.CoordinateSystem
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * A GeoTIFF read as an [ArrayDataset], as rioxarray reads one: a variable over its bands (when it has several), its
 * rows and its columns; the coordinates of the centers of its cells, longitudes and latitudes in a geographic system,
 * x and y in a projected one ([crs]: its GeoKeys, an EPSG code of the table of [CoordinateSystem]); its overviews as
 * [levels]. Read through any [RandomAccessSource]: a file, an entry of a zip, a document on a web server by ranges (a
 * Cloud Optimized GeoTIFF: its directories at once, then only the tiles read).
 *
 * Numbers only: a picture (RGB, YCbCr, CMYK, a palette) and classes with a color table are
 * refused ([UnsupportedTiffException]). An alpha band (unassociated or associated) is no variable: where it is 0, the
 * other bands have no value. The internal mask of GDAL (an image of 1 bit of the file for the image and one for each
 * overview, as `gdal_translate -mask` and `rio cogeo --add-mask` write) likewise: where it is 0, no value. The NoData
 * of GDAL is no value too (with a mask as well, either one leaves a cell without value: GDAL then takes the mask
 * alone), and the scale and offset of its metadata are applied.
 * A geotransform with a rotation, or no georeferencing, gives no coordinates: the rows and columns are then indices.
 *
 * @author Luc Girardin
 */
class GeoTiffDataset private constructor(
    private val image: TiffImage,
    /** The samples of the bands of the variable (those of the TIFF without its alpha). */
    private val samples: IntArray,
    /** The sample of the alpha, -1 for none. */
    private val alpha: Int,
    /** The name of the variable. */
    private val variableName: String,
    /** The labels of the bands (their descriptions), null when they are not all described. */
    private val bandLabels: List<String>?,
    /** The geotransform of the corner of the first cell (GDAL's: x0, dx, rx, y0, ry, dy), null without one. */
    private val transform: DoubleArray?,
    /** Whether the coordinates are longitudes and latitudes (a geographic system), else projected. */
    private val geographic: Boolean,
    override val crs: CoordinateSystem?,
    /** Why the coordinate system is not known, null when it is (or when the GeoTIFF has none). */
    val crsProblem: String?,
    override val title: String?,
    private val overviewImages: List<TiffImage>,
    /** The internal mask of [image] (of each overview, its own), null without one. */
    private val mask: TiffImage?,
    /** The masks of the overviews, the mask of each found by its size. */
    private val overviewMasks: List<TiffImage>,
    /**
     * The image whose metadata gives the scale, offset, unit and description of the bands and their NoData: the full
     * image for an overview (GDAL writes them there only).
     */
    private val metadataImage: TiffImage = image,
    /** What it reads from, closed with it: its file (none for an overview, whose file is that of the full image). */
    private val reader: AutoCloseable? = null,
) : ArrayDataset {
    override fun close() {
        reader?.close()
    }

    private val width = image.width
    private val height = image.height
    private val rotated = transform != null && (transform[2] != 0.0 || transform[4] != 0.0)

    /** The dimensions of the rows and columns: latitude and longitude in a geographic system, else y and x. */
    private val yName = if (geographic && transform != null && !rotated) "latitude" else "y"
    private val xName = if (geographic && transform != null && !rotated) "longitude" else "x"
    private val bands = samples.size

    override val dimensions: Map<String, Int> = LinkedHashMap<String, Int>().apply {
        if (bands > 1) put(BAND, bands)
        put(yName, height)
        put(xName, width)
    }

    private val value = Variable()

    private val coordinateVariables: List<ArrayVariable> = buildList {
        if (bands > 1) add(Coordinate(BAND, if (bandLabels != null) null else DoubleArray(bands) { it + 1.0 }, bandLabels, emptyMap()))
        if (transform != null && !rotated) {
            val ys = DoubleArray(height) { transform[3] + (it + 0.5) * transform[5] }
            val xs = DoubleArray(width) { transform[0] + (it + 0.5) * transform[1] }
            if (geographic) {
                add(Coordinate(yName, ys, null, mapOf("standard_name" to "latitude", "units" to "degrees_north")))
                add(Coordinate(xName, xs, null, mapOf("standard_name" to "longitude", "units" to "degrees_east")))
            } else {
                add(Coordinate(yName, ys, null, mapOf("standard_name" to "projection_y_coordinate", "axis" to "Y", "units" to "m")))
                add(Coordinate(xName, xs, null, mapOf("standard_name" to "projection_x_coordinate", "axis" to "X", "units" to "m")))
            }
        }
    }

    override val variables: List<ArrayVariable> = coordinateVariables + value

    override val coordinates: Map<String, ArrayVariable> = coordinateVariables.associateBy { it.name }

    override val auxiliaryCoordinates: List<ArrayVariable> get() = emptyList()

    override val defaultSpread: List<String> get() = if (bands > 1) listOf(BAND) else emptyList()

    /** Its overviews (reduced resolutions of its image, finest first), as datasets of the same variable. */
    override val levels: List<ArrayDataset> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        overviewImages.map { overview ->
            // The same corner, cells as much larger as the overview is smaller
            val t = transform?.copyOf()?.also {
                val sx = width.toDouble() / overview.width
                val sy = height.toDouble() / overview.height
                it[1] *= sx; it[2] *= sy; it[4] *= sx; it[5] *= sy
            }
            val mask = overviewMasks.firstOrNull { it.width == overview.width && it.height == overview.height }
            GeoTiffDataset(overview, samples, alpha, variableName, bandLabels, t, geographic, crs, crsProblem, title, emptyList(), mask, emptyList(), metadataImage = image)
        }
    }

    override fun toString(): String = "GeoTiffDataset($variableName: $dimensions, ${crs?.name ?: if (geographic) "geographic" else "no coordinate system"})"

    /** The variable of the bands, decoded: NoData, transparent and masked cells NaN, the scale and offset of each band applied. */
    private inner class Variable : ArrayVariable {
        override val name: String get() = variableName
        override val dimensions: List<String> = this@GeoTiffDataset.dimensions.keys.toList()
        override val shape: IntArray = this@GeoTiffDataset.dimensions.values.toIntArray()
        override val chunkShape: IntArray = (if (bands > 1) intArrayOf(1) else IntArray(0)) + intArrayOf(image.blockHeight, image.blockWidth)

        private val metadata = metadataImage.gdalMetadata
        private fun bandItem(sample: Int, role: String) = metadata.firstOrNull { it.sample == sample && it.role == role }?.value
        private val scales = DoubleArray(bands) { bandItem(samples[it], "scale")?.toDoubleOrNull() ?: 1.0 }
        private val offsets = DoubleArray(bands) { bandItem(samples[it], "offset")?.toDoubleOrNull() ?: 0.0 }
        private val noData = image.noData ?: metadataImage.noData
        private val attributes: Map<String, String> = buildMap {
            samples.map { bandItem(it, "unittype") }.distinct().singleOrNull()?.takeIf { it.isNotBlank() }?.let { put("units", it) }
            if (bands == 1) bandItem(samples[0], "description")?.takeIf { it.isNotBlank() && it != variableName }?.let { put("long_name", it) }
        }

        override fun attribute(name: String): String? = attributes[name]
        override val isTime: Boolean get() = false
        override val isString: Boolean get() = false

        override suspend fun read(selection: List<ArraySlice>?): DoubleArray {
            val s = selection ?: dimensions.mapIndexed { k, _ -> ArraySlice.all(shape[k]) }
            val bandSlice = if (bands > 1) s[0] else ArraySlice.index(0)
            val rows = s[s.size - 2]
            val columns = s[s.size - 1]
            val out = DoubleArray(bandSlice.count * rows.count * columns.count)
            if (out.isEmpty()) return out
            // The window holding the cells selected, read once for every band (and the alpha)
            val y0 = rows.start
            val y1 = rows[rows.count - 1]
            val x0 = columns.start
            val x1 = columns[columns.count - 1]
            require(y1 < height && x1 < width) { "Cells $y1, $x1 beyond the image of $height x $width" }
            val wanted = IntArray(bandSlice.count) { samples[bandSlice[it]] } + (if (alpha >= 0) intArrayOf(alpha) else IntArray(0))
            val windowWidth = x1 - x0 + 1
            val read = image.read(wanted, x0, y0, windowWidth, y1 - y0 + 1)
            val transparent = if (alpha >= 0) read.last() else null
            val valid = mask?.read(intArrayOf(0), x0, y0, windowWidth, y1 - y0 + 1)?.get(0)
            var k = 0
            for (b in 0 until bandSlice.count) {
                val band = bandSlice[b]
                val values = read[b]
                val scale = scales[band]
                val offset = offsets[band]
                for (r in 0 until rows.count) {
                    val base = (rows[r] - y0) * windowWidth
                    for (c in 0 until columns.count) {
                        val i = base + columns[c] - x0
                        val v = values[i]
                        val none = v.isNaN() || isNoData(v) || (transparent != null && transparent[i] == 0.0) || (valid != null && valid[i] == 0.0)
                        out[k++] = if (none) Double.NaN else v * scale + offset
                    }
                }
            }
            return out
        }

        /** Whether [v] is the NoData of the image, as a float of its samples may hold it. */
        private fun isNoData(v: Double): Boolean {
            val n = noData ?: return false
            return v == n || (n.isFinite() && v.toFloat() == n.toFloat())
        }

        override suspend fun readTimes(selection: List<ArraySlice>?): Array<Instant?> = throw IllegalStateException("$name is not a time")

        override suspend fun readStrings(selection: List<ArraySlice>?): Array<String?> = throw IllegalStateException("$name is not a text")
    }

    /** A coordinate: numbers ([values]) or texts ([texts], the labels of the bands). */
    private class Coordinate(
        override val name: String,
        private val values: DoubleArray?,
        private val texts: List<String>?,
        private val attributes: Map<String, String>,
    ) : ArrayVariable {
        override val dimensions: List<String> = listOf(name)
        override val shape: IntArray = intArrayOf(values?.size ?: texts!!.size)
        override val chunkShape: IntArray get() = shape
        override fun attribute(name: String): String? = attributes[name]
        override val isTime: Boolean get() = false
        override val isString: Boolean get() = texts != null

        private fun indices(selection: List<ArraySlice>?): IntArray {
            val s = selection?.single() ?: ArraySlice.all(shape[0])
            return IntArray(s.count) { s[it] }
        }

        override suspend fun read(selection: List<ArraySlice>?): DoubleArray {
            val v = values ?: throw IllegalStateException("$name is a text")
            return indices(selection).map { v[it] }.toDoubleArray()
        }

        override suspend fun readTimes(selection: List<ArraySlice>?): Array<Instant?> = throw IllegalStateException("$name is not a time")

        override suspend fun readStrings(selection: List<ArraySlice>?): Array<String?> {
            val t = texts ?: throw IllegalStateException("$name is not a text")
            return indices(selection).map<String?> { t[it] }.toTypedArray()
        }
    }

    companion object {
        /** The dimension of the bands, when there are several. */
        const val BAND = "band"

        /**
         * The GeoTIFF of [source], [name] its file name ("dem.tif": the name of its variable, unless its single band is
         * described): its directories read (at the beginning of a COG), not its samples.
         */
        suspend fun open(source: RandomAccessSource, name: String): GeoTiffDataset {
            val tiff = try {
                TiffReader.open(source)
            } catch (e: Throwable) {
                source.close()
                throw e
            }
            try {
                return open(tiff, name)
            } catch (e: Throwable) {
                // A picture, or no raster: the file closed
                tiff.close()
                throw e
            }
        }

        private fun open(tiff: TiffReader, name: String): GeoTiffDataset {
            val images = tiff.images.filter { !it.isMask }
            val image = images.firstOrNull { !it.isReducedResolution } ?: throw IllegalArgumentException("$name has no image")
            refusePictures(image, name)
            // The bands: all but the alpha (an extra sample of value 1 or 2)
            val samplesPerPixel = image.samplesPerPixel
            val extra = image.ints(TiffTags.EXTRA_SAMPLES) ?: IntArray(0)
            val alpha = extra.indexOfFirst { it == 1 || it == 2 }.let { if (it < 0) -1 else samplesPerPixel - extra.size + it }
            val samples = (0 until samplesPerPixel).filter { it != alpha }.toIntArray()
            require(samples.isNotEmpty()) { "$name has no band of values" }
            val metadata = image.gdalMetadata
            val descriptions = samples.map { s -> metadata.firstOrNull { it.sample == s && it.role == "description" }?.value?.takeIf { it.isNotBlank() } }
            val stem = name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("""\.(tiff?|gtiff)$""", RegexOption.IGNORE_CASE), "")
            val variableName = if (samples.size == 1) descriptions[0] ?: stem else stem
            val bandLabels = if (descriptions.all { it != null } && descriptions.distinct().size == descriptions.size) descriptions.map { it!! } else null

            // The georeferencing: its coordinate system, its geotransform
            val keys = image.geoKeys
            val projectedCode = image.geoKey(GeoKeys.PROJECTED_CS_TYPE)
            val geographicCode = image.geoKey(GeoKeys.GEOGRAPHIC_TYPE)
            val modelType = image.geoKey(GeoKeys.MODEL_TYPE) ?: if (projectedCode != null) 1 else if (geographicCode != null) 2 else null
            val geographic = modelType == 2
            var crsProblem: String? = null
            val crs = if (modelType == 1) {
                if (projectedCode == null || projectedCode == GeoKeys.USER_DEFINED) {
                    crsProblem = "$name: a projected coordinate system without an EPSG code"
                    null
                } else {
                    try {
                        CoordinateSystem.epsg(projectedCode).takeIf { it.isSupported }
                            ?: null.also { crsProblem = "$name: EPSG:$projectedCode is not supported" }
                    } catch (e: IllegalArgumentException) {
                        crsProblem = "$name: ${e.message}"
                        null
                    }
                }
            } else null
            val transform = if (keys.isEmpty() && !image.has(TiffTags.MODEL_TIEPOINT) && !image.has(TiffTags.MODEL_TRANSFORMATION)) null else geoTransform(image)
            val title = metadata.firstOrNull { it.sample == null && it.name == "TITLE" }?.value ?: stem
            val overviews = images.filter { it.isReducedResolution && it.samplesPerPixel == samplesPerPixel }
                .sortedByDescending { it.width.toLong() * it.height }
            // The internal masks (transparency masks of a sample, GDAL's): that of the image, and those of its overviews
            val masks = tiff.images.filter { it.isMask && it.samplesPerPixel == 1 }
            val mask = masks.firstOrNull { !it.isReducedResolution && it.width == image.width && it.height == image.height }
            val overviewMasks = masks.filter { it.isReducedResolution }
            return GeoTiffDataset(image, samples, alpha, variableName, bandLabels, transform, geographic, crs, crsProblem, title, overviews, mask, overviewMasks, reader = tiff)
        }

        /** Refuses what is not a raster of numbers: a picture, classes with a color table. */
        private fun refusePictures(image: TiffImage, name: String) {
            if (image.has(TiffTags.COLOR_MAP)) throw UnsupportedTiffException("$name holds classes with a color table, not numbers")
            when (image.photometricInterpretation) {
                2 -> throw UnsupportedTiffException("$name is a picture (RGB), not a raster of numbers")
                3 -> throw UnsupportedTiffException("$name holds classes with a color table, not numbers")
                5 -> throw UnsupportedTiffException("$name is a picture (CMYK), not a raster of numbers")
                6 -> throw UnsupportedTiffException("$name is a picture (YCbCr), not a raster of numbers")
                8, 9, 10 -> throw UnsupportedTiffException("$name is a picture (CIELab), not a raster of numbers")
                4 -> throw UnsupportedTiffException("$name is a mask, not a raster of numbers")
            }
        }

        /**
         * The geotransform of the corner of the first cell, as GDAL's (x0, dx, rx, y0, ry, dy): from the
         * ModelTransformation, else the tie point and the pixel scale; the tie point of a PixelIsPoint raster is at the
         * center of its cell (half a cell from its corner), as GDAL takes it.
         */
        private fun geoTransform(image: TiffImage): DoubleArray? {
            val pixelIsPoint = image.geoKey(GeoKeys.RASTER_TYPE) == 2
            val half = if (pixelIsPoint) 0.5 else 0.0
            val matrix = image.doubles(TiffTags.MODEL_TRANSFORMATION)
            if (matrix != null && matrix.size >= 8) {
                val t = doubleArrayOf(matrix[3], matrix[0], matrix[1], matrix[7], matrix[4], matrix[5])
                // Shifted by half a cell from the center of the first to its corner
                t[0] -= half * (t[1] + t[2])
                t[3] -= half * (t[4] + t[5])
                return t
            }
            val tie = image.doubles(TiffTags.MODEL_TIEPOINT) ?: return null
            val scale = image.doubles(TiffTags.MODEL_PIXEL_SCALE) ?: return null
            if (tie.size < 6 || scale.size < 2) return null
            val dx = scale[0]
            val dy = -scale[1]
            return doubleArrayOf(tie[3] - (tie[0] + half) * dx, dx, 0.0, tie[4] - (tie[1] + half) * dy, 0.0, dy)
        }
    }
}
