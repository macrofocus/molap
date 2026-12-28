/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.tiff

import org.molap.io.HttpSource
import org.molap.io.RandomAccessSource
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Reads the TIFF files written by GDAL (src/jvmTest/resources/tiff, by its generate.py): every sample is computable
 * from its band, row and column ([value], as generate.py's value()).
 */
class TiffReaderTest {
    private fun bytes(name: String): ByteArray = javaClass.getResource("/tiff/$name")!!.readBytes()

    private fun open(name: String): TiffReader = TiffReader.parse(bytes(name))

    /** The sample of [band] at [row] and [column] of the files of [type] (u1, u4, u8, i8, i16, u16, i32, f16, f32, f64). */
    private fun value(band: Int, row: Int, column: Int, type: String): Double {
        val v = band * 1000 + row * 37 + column
        return when (type) {
            "u1" -> if (v % 3 == 0) 1.0 else 0.0
            "u4" -> (v % 16).toDouble()
            "u8" -> (v % 251).toDouble()
            "i8" -> (v % 251 - 125).toDouble()
            "i16", "i32" -> (v - 500).toDouble()
            "f16" -> (v % 500) * 0.25
            "f32", "f64" -> v + 0.25
            else -> v.toDouble()
        }
    }

    /** Checks the [bands] read in the window at [x], [y] of [width] × [height]. */
    private fun check(image: TiffImage, type: String, bands: IntArray, x: Int, y: Int, width: Int, height: Int, name: String) {
        val read = image.readNow(bands, x, y, width, height)
        assertEquals(bands.size, read.size)
        for ((w, band) in bands.withIndex()) {
            assertEquals(width * height, read[w].size, name)
            for (r in 0 until height) for (c in 0 until width) {
                assertEquals(value(band, y + r, x + c, type), read[w][r * width + c], "$name band $band at row ${y + r}, column ${x + c}")
            }
        }
    }

    private class Layout(val name: String, val type: String, val bands: Int, val compression: Int, val predictor: Int, val planar: Int, val tiled: Boolean)

    private val layouts = listOf(
        Layout("strips_none_u8.tif", "u8", 1, TiffCompression.NONE, 1, 1, false),
        Layout("tiles_deflate_i16_pixel.tif", "i16", 3, TiffCompression.ADOBE_DEFLATE, 2, 1, true),
        Layout("tiles_lzw_f32_band.tif", "f32", 2, TiffCompression.LZW, 3, 2, true),
        Layout("strips_zstd_u16.tif", "u16", 2, TiffCompression.ZSTD, 2, 1, false),
        Layout("big_packbits_f64.tif", "f64", 1, TiffCompression.PACKBITS, 1, 1, true),
        Layout("bigendian_lzw_i32.tif", "i32", 2, TiffCompression.LZW, 2, 1, false),
        Layout("strips_deflate_i8.tif", "i8", 1, TiffCompression.ADOBE_DEFLATE, 1, 1, false),
        Layout("tiles_deflate_f16.tif", "f16", 1, TiffCompression.ADOBE_DEFLATE, 3, 1, true),
        // Packed in bytes, each row from a byte
        Layout("strips_none_u1.tif", "u1", 1, TiffCompression.NONE, 1, 1, false),
        Layout("tiles_deflate_u4_pixel.tif", "u4", 2, TiffCompression.ADOBE_DEFLATE, 1, 1, true),
    )

    @Test
    fun readsEveryLayout() {
        for (layout in layouts) {
            val tiff = open(layout.name)
            assertEquals(1, tiff.images.size, layout.name)
            val image = tiff.images[0]
            assertEquals(37, image.width, layout.name)
            assertEquals(23, image.height, layout.name)
            assertEquals(layout.bands, image.samplesPerPixel, layout.name)
            assertEquals(layout.compression, image.compression, layout.name)
            assertEquals(layout.predictor, image.predictor, layout.name)
            assertEquals(layout.planar, image.planarConfiguration, layout.name)
            assertEquals(layout.tiled, image.isTiled, layout.name)
            assertEquals(layout.name.startsWith("big_"), tiff.isBigTiff, layout.name)
            assertEquals(!layout.name.startsWith("bigendian"), tiff.littleEndian, layout.name)
            check(image, layout.type, IntArray(layout.bands) { it }, 0, 0, 37, 23, layout.name)
        }
    }

    @Test
    fun readsWindows() {
        for (layout in layouts) {
            val image = open(layout.name).images[0]
            val bands = IntArray(layout.bands) { layout.bands - 1 - it }
            // across blocks, at the last row and column (partial blocks), a single pixel, nothing
            check(image, layout.type, bands, 15, 4, 19, 13, layout.name)
            check(image, layout.type, bands, 30, 20, 7, 3, layout.name)
            check(image, layout.type, bands, 36, 22, 1, 1, layout.name)
            check(image, layout.type, bands, 5, 5, 0, 0, layout.name)
            check(image, layout.type, intArrayOf(layout.bands - 1), 16, 16, 21, 7, layout.name)
        }
        val image = open("tiles_deflate_i16_pixel.tif").images[0]
        assertFailsWith<IllegalArgumentException> { image.readNow(intArrayOf(0), 30, 0, 8, 1) }
        assertFailsWith<IllegalArgumentException> { image.readNow(intArrayOf(3)) }
    }

    @Test
    fun fillsTheBlocksNotStored() {
        val image = open("sparse_nodata_f32.tif").images[0]
        assertEquals(-9999.0, image.noData)
        val read = image.readNow()[0]
        for (r in 0 until 23) for (c in 0 until 37) {
            assertEquals(if (r < 16) value(0, r, c, "f32") else -9999.0, read[r * 37 + c], "row $r, column $c")
        }
    }

    @Test
    fun readsTheGeoreferencing() {
        val image = open("georeferenced_lv95.tif").images[0]
        assertEquals(1, image.geoKey(GeoKeys.MODEL_TYPE))
        assertEquals(1, image.geoKey(GeoKeys.RASTER_TYPE))
        assertEquals(2056, image.geoKey(GeoKeys.PROJECTED_CS_TYPE))
        assertEquals("CH1903+ / LV95", image.geoKeys[GeoKeys.CITATION])
        assertNull(image.geoKey(GeoKeys.CITATION))
        assertContentEquals(doubleArrayOf(10.0, 10.0, 0.0), image.doubles(TiffTags.MODEL_PIXEL_SCALE))
        assertContentEquals(doubleArrayOf(0.0, 0.0, 0.0, 2600000.0, 1200000.0, 0.0), image.doubles(TiffTags.MODEL_TIEPOINT))
        assertEquals(-9999.0, image.noData)
        val metadata = image.gdalMetadata
        assertEquals("A test <grid> & more", metadata.single { it.name == "TITLE" }.value)
        assertEquals(GdalMetadataItem("DESCRIPTION", 0, "description", "elevation"), metadata.single { it.role == "description" })
        assertEquals("0.5", metadata.single { it.role == "scale" }.value)
        assertEquals("100", metadata.single { it.role == "offset" }.value)
        assertEquals("m", metadata.single { it.role == "unittype" }.value)
        // the samples as stored: the scale and offset are for their users
        check(image, "f32", intArrayOf(0), 0, 0, 37, 23, "georeferenced")
        assertTrue(open("strips_none_u8.tif").images[0].geoKeys.isEmpty())
    }

    /** A source that suspends on every read, and counts them. */
    private class Counting(private val bytes: ByteArray) : RandomAccessSource {
        var reads = 0
        override val size: Long get() = bytes.size.toLong()

        override suspend fun read(offset: Long, length: Int): ByteArray {
            reads++
            yield()
            return bytes.copyOfRange(offset.toInt(), minOf(bytes.size, offset.toInt() + length))
        }
    }

    @Test
    fun readsACloudOptimizedGeoTiffByParts() = runBlocking {
        val source = Counting(bytes("cog_deflate_u16.tif"))
        val tiff = TiffReader.open(source)
        // its directories and their tags at its beginning: read at once
        assertEquals(1, source.reads)
        assertEquals(listOf(300 to 200, 150 to 100, 75 to 50, 37 to 25, 18 to 12, 9 to 6), tiff.images.map { it.width to it.height })
        assertFalse(tiff.images[0].isReducedResolution)
        assertTrue(tiff.images.drop(1).all { it.isReducedResolution })
        assertEquals(4326, tiff.images[0].geoKey(GeoKeys.GEOGRAPHIC_TYPE))
        // a window over 2 × 2 tiles of 16: one read per row of tiles
        source.reads = 0
        val read = tiff.images[0].read(intArrayOf(0), 100, 90, 20, 20)[0]
        assertEquals(2, source.reads)
        for (r in 0 until 20) for (c in 0 until 20) assertEquals(value(0, 90 + r, 100 + c, "u16"), read[r * 20 + c])
        // the whole image, and an overview
        assertEquals(value(0, 199, 299, "u16"), tiff.images[0].read()[0][199 * 300 + 299])
        assertEquals(150 * 100, tiff.images[1].read()[0].size)
    }

    @Test
    fun readsByRangesFromAWebServer() {
        val bytes = bytes("cog_deflate_u16.tif")
        var ranges = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            val range = exchange.requestHeaders.getFirst("Range")
            when {
                exchange.requestMethod == "HEAD" -> {
                    exchange.responseHeaders.add("Content-Length", bytes.size.toString())
                    exchange.sendResponseHeaders(200, -1)
                }
                range != null -> {
                    ranges++
                    val (from, to) = range.removePrefix("bytes=").split('-').map { it.toInt() }
                    val part = bytes.copyOfRange(from, minOf(bytes.size, to + 1))
                    exchange.responseHeaders.add("Content-Range", "bytes $from-${from + part.size - 1}/${bytes.size}")
                    exchange.sendResponseHeaders(206, part.size.toLong())
                    exchange.responseBody.write(part)
                }
                else -> {
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.write(bytes)
                }
            }
            exchange.close()
        }
        server.start()
        try {
            runBlocking {
                val source = HttpSource.open("http://127.0.0.1:${server.address.port}/cog.tif")
                // its size asked (HEAD, or a range of one byte), then its beginning in one range
                ranges = 0
                val tiff = TiffReader.open(source)
                assertEquals(1, ranges)
                val read = tiff.images[0].read(intArrayOf(0), 250, 150, 10, 10)[0]
                assertEquals(2, ranges)
                assertEquals(value(0, 155, 255, "u16"), read[5 * 10 + 5])
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun refusesWhatItDoesNotDecode() {
        val image = open("jpeg_u8.tif").images[0]
        assertEquals(TiffCompression.JPEG, image.compression)
        val e = assertFailsWith<UnsupportedTiffException> { image.readNow() }
        assertTrue("JPEG" in e.message!!, e.message)
    }

    @Test
    fun rejectsWhatIsNotATiff() {
        assertFailsWith<IllegalArgumentException> { TiffReader.parse(ByteArray(4)) }
        assertFailsWith<IllegalArgumentException> { TiffReader.parse("NOT A TIFF FILE AT ALL".encodeToByteArray()) }
        val whole = bytes("tiles_deflate_i16_pixel.tif")
        assertFailsWith<IllegalArgumentException> { TiffReader.parse(whole.copyOf(whole.size / 2)).images[0].readNow() }
        assertFailsWith<IllegalArgumentException> { TiffReader.parse(whole.copyOf(100)) }
    }
}
