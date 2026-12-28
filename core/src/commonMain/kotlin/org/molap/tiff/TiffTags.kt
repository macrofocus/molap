/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.tiff

/**
 * The numbers of the TIFF tags the reader uses or that its users ask for (TIFF 6, its technical notes, GeoTIFF 1.1, GDAL).
 *
 * @author Luc Girardin
 */
object TiffTags {
    /** What the image is among those of the file: a reduced one, a page or a mask, by bits. */
    const val NEW_SUBFILE_TYPE = 254
    /** The width of the image, in pixels. */
    const val IMAGE_WIDTH = 256
    /** The height of the image, in pixels. */
    const val IMAGE_LENGTH = 257
    /** The bits of each sample of a pixel. */
    const val BITS_PER_SAMPLE = 258
    /** How the data is compressed, one of [TiffCompression]. */
    const val COMPRESSION = 259
    /** What the samples mean: gray, RGB, indices into a colour map… */
    const val PHOTOMETRIC_INTERPRETATION = 262
    /** The order of the bits in a byte. */
    const val FILL_ORDER = 266
    /** Where each strip starts in the file. */
    const val STRIP_OFFSETS = 273
    /** The number of samples of a pixel, or bands. */
    const val SAMPLES_PER_PIXEL = 277
    /** The number of rows of a strip. */
    const val ROWS_PER_STRIP = 278
    /** The number of bytes of each strip. */
    const val STRIP_BYTE_COUNTS = 279
    /** Whether the samples are stored pixel by pixel (1) or band by band (2). */
    const val PLANAR_CONFIGURATION = 284
    /** What was done to the values before they were compressed, such as taking their differences. */
    const val PREDICTOR = 317
    /** The colours that the values are indices of. */
    const val COLOR_MAP = 320
    /** The width of a tile, in pixels. */
    const val TILE_WIDTH = 322
    /** The height of a tile, in pixels. */
    const val TILE_LENGTH = 323
    /** Where each tile starts in the file. */
    const val TILE_OFFSETS = 324
    /** The number of bytes of each tile. */
    const val TILE_BYTE_COUNTS = 325
    /** What the samples beyond those of the colour are, such as an opacity. */
    const val EXTRA_SAMPLES = 338
    /** Whether the samples are unsigned integers (1), signed integers (2) or floating-point numbers (3). */
    const val SAMPLE_FORMAT = 339
    /** The size of a pixel in the units of the map (GeoTIFF). */
    const val MODEL_PIXEL_SCALE = 33550
    /** Points of the image with their position on the map (GeoTIFF). */
    const val MODEL_TIEPOINT = 33922
    /** The matrix from the pixels to the positions on the map (GeoTIFF). */
    const val MODEL_TRANSFORMATION = 34264
    /** The GeoKeys, which describe the coordinate system (GeoTIFF). */
    const val GEO_KEY_DIRECTORY = 34735
    /** The values of the GeoKeys that are doubles. */
    const val GEO_DOUBLE_PARAMS = 34736
    /** The values of the GeoKeys that are texts. */
    const val GEO_ASCII_PARAMS = 34737
    /** The metadata of GDAL, in XML. */
    const val GDAL_METADATA = 42112
    /** The value that stands for no data, as a text (GDAL). */
    const val GDAL_NODATA = 42113
}

/**
 * The values of the Compression tag, those read and those refused ([TiffImage.read]).
 *
 * @author Luc Girardin
 */
object TiffCompression {
    /** No compression. */
    const val NONE = 1
    /** LZW. */
    const val LZW = 5
    /** JPEG as TIFF 6 defined it, replaced by [JPEG]. */
    const val OLD_JPEG = 6
    /** JPEG. */
    const val JPEG = 7
    /** Deflate, in the zlib format. */
    const val ADOBE_DEFLATE = 8
    /** PackBits, a run-length encoding. */
    const val PACKBITS = 32773
    /** Deflate, in the zlib format, under its older number. */
    const val DEFLATE = 32946
    /** LERC, of Esri. */
    const val LERC = 34887
    /** LZMA. */
    const val LZMA = 34925
    /** Zstandard. */
    const val ZSTD = 50000
    /** WebP. */
    const val WEBP = 50001
    /** JPEG XL. */
    const val JPEG_XL = 50002

    /** Whether [TiffImage.read] decodes it. */
    fun isSupported(compression: Int): Boolean =
        compression == NONE || compression == LZW || compression == ADOBE_DEFLATE || compression == DEFLATE ||
            compression == PACKBITS || compression == ZSTD

    /** Its name, for messages. */
    fun name(compression: Int): String = when (compression) {
        NONE -> "none"
        LZW -> "LZW"
        OLD_JPEG, JPEG -> "JPEG"
        ADOBE_DEFLATE, DEFLATE -> "DEFLATE"
        PACKBITS -> "PackBits"
        LERC -> "LERC"
        LZMA -> "LZMA"
        ZSTD -> "zstd"
        WEBP -> "WebP"
        JPEG_XL -> "JPEG XL"
        else -> "$compression"
    }
}

/**
 * The numbers of the GeoKeys most asked for (GeoTIFF 1.1).
 *
 * @author Luc Girardin
 */
object GeoKeys {
    /** 1 projected, 2 geographic, 3 geocentric. */
    const val MODEL_TYPE = 1024

    /** 1 PixelIsArea (the default), 2 PixelIsPoint. */
    const val RASTER_TYPE = 1025
    /** The name of the coordinate system. */
    const val CITATION = 1026

    /** The EPSG code of the geographic coordinate system. */
    const val GEOGRAPHIC_TYPE = 2048

    /** The EPSG code of the projected coordinate system. */
    const val PROJECTED_CS_TYPE = 3072
    /** The name of the projected coordinate system. */
    const val PROJECTED_CITATION = 3073

    /** The EPSG code of the vertical coordinate system. */
    const val VERTICAL_CS_TYPE = 4096

    /** The value of a GeoKey meaning "user-defined": the system is described by other keys. */
    const val USER_DEFINED = 32767
}

/**
 * An item of the GDAL metadata of a TIFF image (the XML of its GDAL_METADATA tag): of the image when [sample] is null,
 * else of that band (0 the first), its [role] (description, scale, offset, unittype) if it has one.
 *
 * @author Luc Girardin
 */
data class GdalMetadataItem(val name: String, val sample: Int?, val role: String?, val value: String)

/** The items of the GDAL_METADATA XML of a TIFF image. */
internal fun parseGdalMetadata(xml: String): List<GdalMetadataItem> =
    // [\s\S]: any character, line breaks too, on every platform
    Regex("""<Item\s+name="([^"]*)"(?:\s+sample="(\d+)")?(?:\s+role="([^"]*)")?\s*>([\s\S]*?)</Item>""")
        .findAll(xml).map { m ->
            // the values escaped by GDAL, then their XML: unescaped twice, as GDAL reads them
            GdalMetadataItem(m.groupValues[1], m.groupValues[2].toIntOrNull(), m.groupValues[3].ifEmpty { null }, unescapeXml(unescapeXml(m.groupValues[4].trim())))
        }.toList()

private fun unescapeXml(text: String) =
    text.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
