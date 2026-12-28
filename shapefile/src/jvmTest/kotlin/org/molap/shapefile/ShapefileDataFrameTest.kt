/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.shapefile

import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.MultiPolygon
import org.macrofocus.kts.geom.Polygon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShapefileDataFrameTest {
    /** The Macrofocus Stimulation Index (see the README.md of its folder in the resources of the tests). */
    private fun sample(extension: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/shapefile/Macrofocus Stimulation Index.$extension")) { "no .$extension" }.use { it.readBytes() }

    @Test
    fun readsTheCountriesOfTheSample() {
        val dataFrame = ShapefileDataFrame(sample("shp"), sample("dbf"), sample("cpg").decodeToString())
        assertEquals(241, dataFrame.rowCount)
        val columns = dataFrame.columns().toList()
        assertEquals(ShapefileDataFrame.GEOMETRY, columns.last())
        assertTrue("NAME" in columns && "COCOA" in columns, "columns: $columns")
        val names = dataFrame.rows().map { dataFrame.getValueAt(it, "NAME") }
        assertTrue("Switzerland" in names, "names: ${names.take(10)}")
        val switzerland = dataFrame.rows().first { dataFrame.getValueAt(it, "NAME") == "Switzerland" }
        val geometry = dataFrame.getValueAt(switzerland, ShapefileDataFrame.GEOMETRY) as Geometry
        assertTrue(geometry is Polygon || geometry is MultiPolygon)
        val center = geometry.envelopeInternal.centre()!!
        assertTrue(center.x in 5.0..11.0 && center.y in 45.0..48.5, "Switzerland at $center")
        assertTrue(dataFrame.getValueAt(switzerland, "COCOA") is Number)
        // UTF-8 as its .cpg says, and a country without figures: null, not 0
        assertTrue("Curaçao" in names)
        assertEquals(null, dataFrame.getValueAt(dataFrame.rows().first { dataFrame.getValueAt(it, "NAME") == "Antarctica" }, "INDEX"))
        // Every country has a shape, and the holes are inside their shells (valid polygons)
        val shapes = dataFrame.rows().map { dataFrame.getValueAt(it, ShapefileDataFrame.GEOMETRY) as Geometry? }
        assertTrue(shapes.all { it != null })
    }

    /** A Shapefile of one point at [x]/[y]: the header of 100 bytes and a record of a point. */
    private fun pointShapefile(x: Double, y: Double): ByteArray {
        val buffer = java.nio.ByteBuffer.allocate(100 + 8 + 20)
        buffer.putInt(0, 9994).putInt(24, (100 + 28) / 2)
        buffer.order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(28, 1000).putInt(32, 1)
        buffer.order(java.nio.ByteOrder.BIG_ENDIAN).putInt(100, 1).putInt(104, 10)
        buffer.order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(108, 1).putDouble(112, x).putDouble(120, y)
        return buffer.array()
    }

    @Test
    fun convertsTheCoordinatesOfTheProjectionFile() {
        // The old observatory of Bern, the origin of the Swiss grid LV95
        val lv95 = """PROJCS["CH1903+_LV95",GEOGCS["GCS_CH1903+",DATUM["D_CH1903+",SPHEROID["Bessel_1841",6377397.155,299.1528128]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]],PROJECTION["Hotine_Oblique_Mercator_Azimuth_Center"],PARAMETER["False_Easting",2600000.0],PARAMETER["False_Northing",1200000.0],PARAMETER["Scale_Factor",1.0],PARAMETER["Azimuth",90.0],PARAMETER["Longitude_Of_Center",7.43958333333333],PARAMETER["Latitude_Of_Center",46.9524055555556],UNIT["Meter",1.0]]"""
        val dataFrame = ShapefileDataFrame(pointShapefile(2_600_000.0, 1_200_000.0), null, projection = lv95)
        assertEquals("CH1903+_LV95", dataFrame.coordinateSystem?.name)
        val point = dataFrame.getValueAt(0, ShapefileDataFrame.GEOMETRY) as org.macrofocus.kts.geom.Point
        assertEquals(7.43864, point.x, 2e-5)
        assertEquals(46.95108, point.y, 2e-5)

        // Without a projection file, and with one that is not supported, the coordinates are those of the file
        val plain = ShapefileDataFrame(pointShapefile(8.5, 47.4), null).getValueAt(0, ShapefileDataFrame.GEOMETRY) as org.macrofocus.kts.geom.Point
        assertEquals(8.5, plain.x)
        val robinson = ShapefileDataFrame(
            pointShapefile(1000.0, 2000.0), null,
            projection = """PROJCS["World_Robinson",GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]],PROJECTION["Robinson"],UNIT["Meter",1.0]]""",
        )
        assertEquals(1000.0, (robinson.getValueAt(0, ShapefileDataFrame.GEOMETRY) as org.macrofocus.kts.geom.Point).x)
        assertEquals("Robinson", robinson.coordinateSystem?.unsupported)
    }

    /** A Shapefile of the points [xs] (all at y 0). */
    private fun pointsShapefile(vararg xs: Double): ByteArray {
        val length = 100 + xs.size * 28
        val buffer = java.nio.ByteBuffer.allocate(length)
        buffer.putInt(0, 9994).putInt(24, length / 2)
        buffer.order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(28, 1000).putInt(32, 1)
        for ((i, x) in xs.withIndex()) {
            val at = 100 + i * 28
            buffer.order(java.nio.ByteOrder.BIG_ENDIAN).putInt(at, i + 1).putInt(at + 4, 10)
            buffer.order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(at + 8, 1).putDouble(at + 12, x).putDouble(at + 20, 0.0)
        }
        return buffer.array()
    }

    /** A .dbf of the [records] (null for deleted ones) of the [fields] (name, type, length, decimals), ISO-8859-1. */
    private fun dbf(fields: List<Triple<String, Char, Pair<Int, Int>>>, records: List<List<String>?>): ByteArray {
        val recordLength = 1 + fields.sumOf { it.third.first }
        val headerLength = 32 + 32 * fields.size + 1
        val out = java.io.ByteArrayOutputStream()
        val header = java.nio.ByteBuffer.allocate(32).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        header.put(0, 3).putInt(4, records.size).putShort(8, headerLength.toShort()).putShort(10, recordLength.toShort())
        out.write(header.array())
        for ((name, type, size) in fields) {
            val descriptor = ByteArray(32)
            name.toByteArray(Charsets.ISO_8859_1).copyInto(descriptor)
            descriptor[11] = type.code.toByte()
            descriptor[16] = size.first.toByte()
            descriptor[17] = size.second.toByte()
            out.write(descriptor)
        }
        out.write(0x0D)
        for (record in records) {
            out.write(if (record == null) '*'.code else ' '.code)
            for ((f, field) in fields.withIndex()) {
                val width = field.third.first
                val text = record?.get(f) ?: ""
                // Numbers on the right, text on the left, as written by the tools
                val padded = if (field.second == 'N') text.padStart(width) else text.padEnd(width)
                out.write(padded.toByteArray(Charsets.ISO_8859_1))
            }
        }
        out.write(0x1A)
        return out.toByteArray()
    }

    @Test
    fun deletedRecordsLeaveOutTheirShapes() {
        val fields = listOf(Triple("NAME", 'C', 10 to 0), Triple("POP", 'N', 8 to 0), Triple("RATE", 'N', 7 to 2), Triple("OK", 'L', 1 to 0))
        val records = listOf(listOf("Zürich", "421878", "1.25", "T"), null, listOf("Genève", "-203856", "", "N"), listOf("", "1.5E3", "-3.5", "?"))
        val dataFrame = ShapefileDataFrame(pointsShapefile(1.0, 2.0, 3.0, 4.0), dbf(fields, records))
        assertEquals(3, dataFrame.rowCount)
        assertEquals(listOf("Zürich", "Genève", null), dataFrame.rows().map { dataFrame.getValueAt(it, "NAME") })
        // Each shape with its own record: the deleted one at x 2 is left out with its record
        assertEquals(listOf(1.0, 3.0, 4.0), dataFrame.rows().map { (dataFrame.getValueAt(it, ShapefileDataFrame.GEOMETRY) as org.macrofocus.kts.geom.Point).x })
        // Integers (one written with an exponent read as a double), decimals, missing values and logicals
        assertEquals(listOf<Any?>(421878, -203856, 1500.0), dataFrame.rows().map { dataFrame.getValueAt(it, "POP") })
        assertEquals(listOf<Any?>(1.25, null, -3.5), dataFrame.rows().map { dataFrame.getValueAt(it, "RATE") })
        assertEquals(listOf<Any?>(true, false, null), dataFrame.rows().map { dataFrame.getValueAt(it, "OK") })
    }
}
