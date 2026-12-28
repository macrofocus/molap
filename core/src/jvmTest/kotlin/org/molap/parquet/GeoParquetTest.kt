/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.junit.Assume.assumeFalse
import org.molap.TestTools
import org.molap.io.ByteArraySink
import org.molap.io.ByteArraySource
import org.molap.io.runNow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.macrofocus.kts.geom.Coordinate
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.GeometryFactory
import org.macrofocus.kts.io.WKTReader
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * GeoParquet 2.0: the files of geoparquet-testing and of DuckDB 2.0 (src/jvmTest/resources/geoparquet, by its
 * generate.py) read as pyarrow, shapely and pyproj read them, their geometries in the longitudes and latitudes of WGS84;
 * the forms of the crs of the Parquet types; the metadata written.
 */
class GeoParquetTest {
    private val root = File(javaClass.getResource("/geoparquet")!!.toURI())
    private val expected = Json.parseToJsonElement(File(root, "expected.json").readText()).jsonObject

    @Test
    fun readsTheFilesAsProjDoes() {
        assertEquals(56, expected.size)
        val failures = ArrayList<String>()
        for ((path, columns) in expected) {
            val frame = runNow { ParquetDataFrame.open(ByteArraySource(File(root, path).readBytes())) }
            val wanted = columns.jsonObject
            if (frame.geometryColumns.keys != wanted.keys) failures += "$path: geometry columns ${frame.geometryColumns.keys}, not ${wanted.keys}"
            for ((column, description) in wanted) {
                if (column !in frame.geometryColumns) continue
                val geometries = description.jsonObject["geometries"]!!.jsonArray
                if (frame.rowCount != geometries.size) failures += "$path: ${frame.rowCount} rows, not ${geometries.size}"
                geometries.forEachIndexed { row, wkt ->
                    val actual = frame.getValueAt(row, column)
                    val message = compare(wkt.jsonPrimitive.contentOrNull, actual)
                    if (message != null) failures += "$path $column $row: $message"
                }
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    /** The geometry in [wkt] against [actual], within a centimeter for the coordinates converted; null if they match. */
    private fun compare(wkt: String?, actual: Any?): String? {
        if (wkt == null) return if (actual == null) null else "$actual, not null"
        if (actual !is Geometry) return "$actual, not $wkt"
        val wanted = WKTReader().read(wkt)
        if (wanted.geometryType != actual.geometryType) return "${actual.geometryType}, not ${wanted.geometryType}"
        if (wanted.isEmpty != actual.isEmpty) return "$actual, not $wkt"
        val a = actual.coordinates!!
        val b = wanted.coordinates!!
        if (a.size != b.size) return "${a.size} coordinates, not ${b.size}"
        for (i in a.indices) {
            val meters = distance(a[i], b[i])
            if (meters > 0.01) return "coordinate $i (${a[i].x}, ${a[i].y}) is $meters m from (${b[i].x}, ${b[i].y})"
            if (!b[i].z.isNaN() && abs(a[i].z - b[i].z) > 1e-9) return "z ${a[i].z}, not ${b[i].z}"
        }
        return null
    }

    private fun distance(a: Coordinate, b: Coordinate): Double {
        if (a.x.isNaN() && b.x.isNaN()) return 0.0
        val dy = (a.y - b.y) * 111_320.0
        val dx = (a.x - b.x) * 111_320.0 * cos(Math.toRadians(b.y))
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    @Test
    fun geometryColumnsAndTheirSystems() {
        fun open(path: String) = runNow { ParquetDataFrame.open(ByteArraySource(File(root, path).readBytes())) }
        // The coordinate system of the Parquet type
        val lv95 = open("duckdb/lv95-v2.parquet").geometryColumns.getValue("geometry")
        assertEquals("CH1903+ / LV95", lv95.coordinateSystem?.name)
        assertNotNull(lv95.conversion)
        assertEquals("planar", lv95.edges)
        // Without metadata, and as GeoParquet 1.0 (a binary column, the PROJJSON of the metadata)
        assertNotNull(open("duckdb/lv95-native.parquet").geometryColumns.getValue("geometry").conversion)
        assertNotNull(open("duckdb/lv95-v1.parquet").geometryColumns.getValue("geometry").conversion)
        // GEOGRAPHY and the edges of the metadata
        assertEquals("spherical", open("geoparquet-testing/encodings/point-native-geography.parquet").geometryColumns.getValue("geometry").edges)
        assertEquals("karney", open("geoparquet-testing/edges/edges-karney.parquet").geometryColumns.getValue("geometry").edges)
        // OGC:CRS84 by default, read as it is
        val default = open("geoparquet-testing/crs/crs-default.parquet").geometryColumns.getValue("geometry")
        assertNull(default.crs)
        assertNull(default.conversion)
        assertTrue(default.coordinateSystem!!.isWgs84)
        // Two columns, one in Web Mercator
        val two = open("geoparquet-testing/multi_geometry/two-geom-columns-different-crs.parquet").geometryColumns
        assertNull(two.getValue("footprint").conversion)
        assertNotNull(two.getValue("centroid").conversion)
        // GDA2020: as good as WGS84
        assertNull(open("geoparquet-testing/epoch/epoch-itrf2014-2020.parquet").geometryColumns.getValue("geometry").conversion)
    }

    /** The forms of the crs of the GEOMETRY type: an authority and a code, srid, projjson, a well-known text. */
    @Test
    fun formsOfTheCrs() {
        // Bern, in LV95 and in WGS84
        val e = 2600000.0
        val n = 1200000.0
        val longitude = 7.43863242087181
        val latitude = 46.9510827718711
        // The PROJJSON DuckDB writes for EPSG:2056, from the Parquet type of its file
        val native = runNow { ParquetFile.open(ByteArraySource(File(root, "duckdb/lv95-native.parquet").readBytes())) }
        val projJson = (native.columns.first { it.name == "geometry" }.leaf.logicalType as LogicalType.GeometryType).crs!!
        val lv95Wkt = "PROJCS[\"CH1903+ / LV95\",GEOGCS[\"CH1903+\",DATUM[\"CH1903+\",SPHEROID[\"Bessel 1841\",6377397.155,299.1528128]," +
            "TOWGS84[674.374,15.056,405.346,0,0,0,0]],PRIMEM[\"Greenwich\",0],UNIT[\"degree\",0.0174532925199433]]," +
            "PROJECTION[\"Hotine_Oblique_Mercator_Azimuth_Center\"],PARAMETER[\"latitude_of_center\",46.9524055555556]," +
            "PARAMETER[\"longitude_of_center\",7.43958333333333],PARAMETER[\"azimuth\",90],PARAMETER[\"rectified_grid_angle\",90]," +
            "PARAMETER[\"scale_factor\",1],PARAMETER[\"false_easting\",2600000],PARAMETER[\"false_northing\",1200000],UNIT[\"metre\",1]]"
        val cases = listOf(
            Triple("EPSG:2056", emptyMap(), true),
            Triple("epsg:2056", emptyMap(), true),
            Triple("srid:2056", emptyMap(), true),
            Triple(projJson, emptyMap(), true),
            Triple("projjson:lv95", mapOf("lv95" to projJson), true),
            Triple(lv95Wkt, emptyMap(), true),
            Triple("OGC:CRS84", emptyMap(), false),
            Triple("EPSG:4326", emptyMap(), false),
            Triple("srid:0", emptyMap(), false),
            Triple("EPSG:999999", emptyMap(), false),
        )
        for ((crs, metadata, converted) in cases) {
            val frame = runNow { ParquetDataFrame.open(ByteArraySource(file(crs, metadata, if (converted) e else longitude, if (converted) n else latitude))) }
            val column = frame.geometryColumns.getValue("geometry")
            assertEquals(crs, column.crs)
            assertEquals(crs == "srid:0", column.isCrsUnknown, crs)
            assertEquals(converted, column.conversion != null, crs)
            val point = frame.getValueAt(0, "geometry") as Geometry
            assertTrue(distance(point.coordinate!!, Coordinate(longitude, latitude)) < 0.01, "$crs: ${point.coordinate}")
        }
        // The crs of the geo metadata when the Parquet type has none, null for unknown
        val unknown = runNow {
            ParquetDataFrame.open(ByteArraySource(file(null, mapOf("geo" to """{"version":"2.0.0","primary_column":"geometry","columns":{"geometry":{"encoding":"WKB","geometry_types":["Point"],"crs":null}}}"""), e, n)))
        }.geometryColumns.getValue("geometry")
        assertTrue(unknown.isCrsUnknown)
        assertNull(unknown.coordinateSystem)
    }

    /** A Parquet file of one point (x, y) in a GEOMETRY column of the [crs], with the key-value [metadata]. */
    private fun file(crs: String?, metadata: Map<String, String>, x: Double, y: Double): ByteArray {
        val sink = ByteArraySink()
        val writer = ParquetWriter(sink, listOf(ColumnSpec("geometry", PhysicalType.BYTE_ARRAY, LogicalType.GeometryType(crs))))
        val wkb = IsoWkb.write(GeometryFactory().createPoint(Coordinate(x, y)))
        writer.writeRowGroup(1) { ColumnValues(ValueKind.BINARY, 1, null, objects = arrayOf(wkb)) }
        writer.finish(metadata)
        return sink.toByteArray()
    }

    /** The files without metadata nor GEOMETRY type: their binary columns named geometry or geography, as WKB in WGS84. */
    @Test
    fun filesOfOlderTools() {
        val sink = ByteArraySink()
        val writer = ParquetWriter(sink, listOf(
            ColumnSpec("geometry", PhysicalType.BYTE_ARRAY),
            ColumnSpec("geography", PhysicalType.BYTE_ARRAY),
            ColumnSpec("other", PhysicalType.BYTE_ARRAY),
        ))
        val wkb = IsoWkb.write(GeometryFactory().createPoint(Coordinate(7.0, 46.0)))
        writer.writeRowGroup(1) { ColumnValues(ValueKind.BINARY, 1, null, objects = arrayOf(wkb)) }
        writer.finish()
        val frame = runNow { ParquetDataFrame.open(ByteArraySource(sink.toByteArray())) }
        assertEquals(setOf("geometry", "geography"), frame.geometryColumns.keys)
        assertEquals("planar", frame.geometryColumns.getValue("geometry").edges)
        assertEquals("spherical", frame.geometryColumns.getValue("geography").edges)
        assertEquals(Geometry::class, frame.getColumnClass("geometry"))
        assertEquals(ByteArray::class, frame.getColumnClass("other"))
    }

    /** The metadata written: version 2.0.0, in OGC:CRS84, the types those of the statistics of Parquet. */
    @Test
    fun writesVersion2() {
        val factory = GeometryFactory()
        val shapes = listOf(
            factory.createPoint(Coordinate(1.0, 2.0)),
            factory.createLineString(arrayOf(Coordinate(0.0, 0.0, 5.0), Coordinate(3.0, 4.0, 6.0))),
            null,
        )
        val frame = ColumnsDataFrame(listOf("name", "shape"), listOf(String::class, Geometry::class), listOf(shapes.indices.map { "row $it" }, shapes))
        val bytes = ByteArraySink().also { frame.writeParquet(it) }.toByteArray()
        val read = runNow { ParquetDataFrame.open(ByteArraySource(bytes)) }
        val geo = Json.parseToJsonElement(read.file.metadata(ParquetKeys.GEO)!!).jsonObject
        assertEquals("2.0.0", geo["version"]!!.jsonPrimitive.content)
        assertEquals("shape", geo["primary_column"]!!.jsonPrimitive.content)
        val column = geo["columns"]!!.jsonObject.getValue("shape").jsonObject
        assertEquals("WKB", column["encoding"]!!.jsonPrimitive.content)
        assertEquals(listOf("LineString Z", "Point"), column["geometry_types"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("[0.0,0.0,3.0,4.0]", column["bbox"].toString())
        // OGC:CRS84: neither crs written
        assertNull(column["crs"])
        val leaf = read.file.columns.first { it.name == "shape" }.leaf
        assertEquals(LogicalType.GeometryType(null), leaf.logicalType)
        val statistics = read.file.metadata.rowGroups[0].columns.first { it.metaData!!.pathInSchema == listOf("shape") }.metaData!!.geospatialStatistics!!
        assertEquals(listOf(1, 1002), statistics.geospatialTypes)
        assertEquals(setOf("shape"), read.geometryColumns.keys)
        assertNull(read.geometryColumns.getValue("shape").conversion)
    }

    /** DuckDB reads the file written as GeoParquet 2.0, its geometries in OGC:CRS84. */
    @Test
    fun readByDuckDb() {
        val duckdb = TestTools.require("duckdb")
        val factory = GeometryFactory()
        val shapes = listOf(factory.createPoint(Coordinate(7.5, 46.5)), factory.createLineString(arrayOf(Coordinate(0.0, 0.0), Coordinate(3.0, 4.0))))
        val frame = ColumnsDataFrame(listOf("shape"), listOf(Geometry::class), listOf(shapes))
        val file = File.createTempFile("molap-geo-", ".parquet")
        try {
            file.writeBytes(ByteArraySink().also { frame.writeParquet(it) }.toByteArray())
            val sql = "LOAD spatial; SELECT ST_AsText(shape) FROM '${file.path}' ORDER BY 1"
            val process = ProcessBuilder(duckdb, "-no-agent", "-csv", "-noheader", "-c", sql).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText().trim()
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), output)
            assumeFalse("DuckDB without its spatial extension (INSTALL spatial)", "spatial" in output && "Error" in output)
            assertEquals(listOf("LINESTRING (0 0, 3 4)", "POINT (7.5 46.5)"), output.lines().map { it.trim('"') }, output)
        } finally {
            file.delete()
        }
    }
}
