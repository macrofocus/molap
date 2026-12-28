/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geojson

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.macrofocus.kts.geom.Coordinate
import org.macrofocus.kts.geom.CoordinateXYM
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.GeometryFactory
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.dataColumnOf
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.json.tree.JsonValue
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.nio.file.Path
import java.util.Date
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals

class GeoJSONDataFrameWriterTest {
    private val factory = GeometryFactory()
    private val point = factory.createPoint(Coordinate(1.0, 2.0))
    private val ring = arrayOf(Coordinate(0.0, 0.0), Coordinate(4.0, 0.0), Coordinate(4.0, 4.0), Coordinate(0.0, 0.0))

    /** [text] parsed, its unquoted values checked too: kotlinx.serialization takes any characters for them. */
    private fun strict(text: String): JsonElement {
        fun check(element: JsonElement) {
            when (element) {
                is JsonArray -> element.forEach(::check)
                is JsonObject -> element.values.forEach(::check)
                is JsonPrimitive -> check(element.isString || LITERAL.matches(element.content)) { "Not a JSON value: ${element.content} in $text" }
            }
        }
        return Json.parseToJsonElement(text).also(::check)
    }

    private fun written(dataFrame: DataFrame<*, *, *>): String {
        val text = GeoJSONDataFrameExporter.exportGeoJSON(dataFrame)
        assertEquals(text, ByteArrayOutputStream().also { dataFrame.writeGeoJson(it) }.toString(Charsets.UTF_8))
        return text
    }

    /** The features written of [dataFrame], each checked to have the members that RFC 7946 asks for. */
    private fun features(dataFrame: DataFrame<*, *, *>): List<JsonObject> {
        val root = strict(written(dataFrame)) as JsonObject
        assertEquals(JsonPrimitive("FeatureCollection"), root["type"])
        return (root.getValue("features") as JsonArray).map { feature ->
            assertEquals(setOf("type", "geometry", "properties"), (feature as JsonObject).keys)
            assertEquals(JsonPrimitive("Feature"), feature["type"])
            feature
        }
    }

    private fun properties(dataFrame: DataFrame<*, *, *>): List<String> = features(dataFrame).map { it.getValue("properties").toString() }

    private fun geometries(dataFrame: DataFrame<*, *, *>): List<String> = features(dataFrame).map { it.getValue("geometry").toString() }

    private fun frame(rows: Int, vararg columns: Pair<String, List<Any?>>) =
        ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, rows - 1), columns.map { (name, values) ->
            val type: KClass<*> = if (name == "geometry") Geometry::class else Any::class
            name to dataColumnOf(type, values)
        })

    @Test
    fun anyNumberOfRows() {
        for (rows in 0..3) {
            val written = features(frame(rows, "a" to List(rows) { it }, "b" to List(rows) { "x$it" }, "geometry" to List(rows) { point }))
            assertEquals(
                List(rows) { strict("""{"type": "Feature", "geometry": {"type": "Point", "coordinates": [1,2]}, "properties": {"a": $it, "b": "x$it"}}""") },
                written.toList<JsonElement>(),
            )
        }
    }

    /** The geometry in any of the columns, or in the only one. */
    @Test
    fun anyColumnTheGeometry() {
        val point = """{"type":"Point","coordinates":[1,2]}"""
        for (rows in 0..2) {
            val geometry = "geometry" to List(rows) { this.point }
            val a = "a" to List(rows) { 1 }
            val b = "b" to List(rows) { 2 }
            for (frame in listOf(frame(rows, geometry, a, b), frame(rows, a, geometry, b), frame(rows, a, b, geometry))) {
                assertEquals(List(rows) { """{"a":1,"b":2}""" }, properties(frame))
                assertEquals(List(rows) { point }, geometries(frame))
            }
            assertEquals(List(rows) { "{}" }, properties(frame(rows, geometry)))
            assertEquals(List(rows) { point }, geometries(frame(rows, geometry)))
        }
    }

    /** A null property is left out, wherever it is; NaN and the infinities are written as null. */
    @Test
    fun nullProperties() {
        val frame = frame(
            4,
            "a" to listOf(1, null, null, null), "geometry" to listOf(point, point, null, point), "b" to listOf(null, 2, null, Double.NaN),
            "c" to listOf(null, null, null, Float.NEGATIVE_INFINITY),
        )
        assertEquals(listOf("""{"a":1}""", """{"b":2}""", "{}", """{"b":null,"c":null}"""), properties(frame))
    }

    /** The geometry is null where the row has none, or the frame no column of them; read again, a column of nulls. */
    @Test
    fun withoutGeometry() {
        assertEquals(listOf("null"), geometries(frame(1, "a" to listOf(1), "geometry" to listOf(null))))
        val frame = frame(2, "a" to listOf(1, 2))
        assertEquals(listOf("null", "null"), geometries(frame))
        val again = GeoJSONDataFrame(written(frame))
        assertEquals(listOf("a", "geometry"), again.columns().toList())
        assertEquals(listOf(null, null), again.rows().map { again.getValueAt(it, "geometry") })
    }

    /** A column called "geometry" that is not one of geometries is a property, and read again as it was. */
    @Test
    fun columnCalledGeometry() {
        val names = listOf("geometry", "a", "b")
        for (order in listOf(listOf(0, 1, 2), listOf(1, 0, 2), listOf(1, 2, 0))) {
            for (geometry in listOf("POINT (1 2)", point)) {
                val columns = order.map { names[it] }
                val frame = ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, 0), order.map { names[it] to dataColumnOf(Any::class, listOf(listOf(geometry, "x", 5.0)[it])) })
                val again = GeoJSONDataFrame(written(frame))
                assertEquals(columns, again.columns().toList())
                assertEquals(order.map { listOf("POINT (1 2)", "x", 5.0)[it] }, columns.map { again.getValueAt(0, it) })
            }
        }
        // beside a column of geometries of another name
        val frame = ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, 0), listOf(
            "geometry" to dataColumnOf(Any::class, listOf("text")), "shape" to dataColumnOf(Geometry::class, listOf(point)), "a" to dataColumnOf(Any::class, listOf("x"))))
        val again = GeoJSONDataFrame(written(frame))
        assertEquals(listOf("geometry (2)" to "text", "a" to "x", "geometry" to "POINT (1 2)"), again.columns().map { it to again.getValueAt(0, it).toString() }.toList())
    }

    /** A cell that cannot be read is left out, the geometry null: the other cells of the row are still written. */
    @Test
    fun aCellThatFailsIsLeftOut() {
        val frame = frame(2, "a" to listOf(1, 2), "geometry" to listOf(point, point), "b" to listOf("x", "y"))
        val point = """{"type":"Point","coordinates":[1,2]}"""
        for ((failingColumn, second) in mapOf("a" to ("""{"b":"y"}""" to point), "geometry" to ("""{"a":2,"b":"y"}""" to "null"), "b" to ("""{"a":2}""" to point))) {
            val failing = object : DataFrame<Int, String, Any?> by frame {
                override fun getValueAt(row: Int, column: String): Any? =
                    if (row == 1 && column == failingColumn) throw IllegalStateException("not loaded") else frame.getValueAt(row, column)
            }
            assertEquals(listOf("""{"a":1,"b":"x"}""", second.first), properties(failing), failingColumn)
            assertEquals(listOf(point, second.second), geometries(failing), failingColumn)
        }
    }

    /** A feature per row all the same. */
    @Test
    fun withoutColumns() {
        for (rows in 0..3) {
            assertEquals(List(rows) { "{}" }, properties(frame(rows)))
            assertEquals(List(rows) { "null" }, geometries(frame(rows)))
        }
    }

    @Test
    fun namesAndTextsAreEscaped() {
        for (text in listOf("a \"quoted\" name", "back\\slash", "new\nline", "\u000C")) {
            val frame = frame(1, text to listOf(text))
            assertEquals(listOf(JsonObject(mapOf(text to JsonPrimitive(text))).toString()), properties(frame))
            assertEquals(text, GeoJSONDataFrame(written(frame)).getValueAt(0, text))
        }
    }

    @Test
    fun bytesAreTheirHexadecimalText() {
        assertEquals(listOf("""{"a":"01ff"}"""), properties(frame(1, "a" to listOf(byteArrayOf(1, -1)))))
    }

    /** Every type of geometry read again as it was written. */
    @Test
    fun geometriesReadAgain() {
        val line = factory.createLineString(arrayOf(Coordinate(1.0, 2.0), Coordinate(3.5, -4.0)))
        val polygon = factory.createPolygon(factory.createLinearRing(ring), arrayOf(factory.createLinearRing(
            arrayOf(Coordinate(2.0, 1.0), Coordinate(3.0, 1.0), Coordinate(3.0, 2.0), Coordinate(2.0, 1.0)))))
        val geometries = listOf(
            point, line, polygon, factory.createMultiPointFromCoords(ring), factory.createMultiLineString(arrayOf(line, line)),
            factory.createMultiPolygon(arrayOf(polygon, polygon)), factory.createGeometryCollection(arrayOf(point, line, polygon)),
        )
        val again = GeoJSONDataFrame(written(frame(geometries.size, "geometry" to geometries)))
        assertEquals(geometries.map { it.toString() }, again.rows().map { again.getValueAt(it, "geometry").toString() })
    }

    /** The elevations are written for every type of geometry, and read again; a measure is none. */
    @Test
    fun elevationsReadAgain() {
        val a = Coordinate(0.0, 0.0, 1.0)
        val b = Coordinate(4.0, 0.0, -2.5)
        val c = Coordinate(4.0, 4.0)
        val line = factory.createLineString(arrayOf(a, b, c))
        val polygon = factory.createPolygon(factory.createLinearRing(arrayOf(a, b, c, a)), arrayOf(factory.createLinearRing(arrayOf(b, a, c, b))))
        val geometries = listOf(
            factory.createPoint(a), line, polygon, factory.createMultiPointFromCoords(arrayOf(a, b, c)), factory.createMultiLineString(arrayOf(line, line)),
            factory.createMultiPolygon(arrayOf(polygon, polygon)), factory.createGeometryCollection(arrayOf(factory.createPoint(b), line, polygon)),
        )
        val again = GeoJSONDataFrame(written(frame(geometries.size, "geometry" to geometries)))
        fun positions(geometry: Geometry) = geometry.geometryType + geometry.coordinates!!.map { Triple(it.x, it.y, it.getZ()) }
        assertEquals(geometries.map { positions(it) }, again.rows().map { positions(again.getGeometry(it)!!) })

        val measured = arrayOf<Coordinate>(CoordinateXYM(1.0, 2.0, 9.0), CoordinateXYM(3.0, 4.0, 9.0))
        for ((geometry, coordinates) in mapOf(factory.createPoint(measured[0]) to "[1,2]", factory.createLineString(measured) to "[[1,2],[3,4]]")) {
            assertEquals(listOf("""{"type":"${geometry.geometryType}","coordinates":$coordinates}"""), geometries(frame(1, "geometry" to listOf(geometry))))
        }
    }

    /** Empty geometries have empty coordinates (RFC 7946, section 3.1). */
    @Test
    fun emptyGeometries() {
        val geometries = mapOf(
            factory.createPoint() to """{"type":"Point","coordinates":[]}""",
            factory.createLineString() to """{"type":"LineString","coordinates":[]}""",
            factory.createPolygon() to """{"type":"Polygon","coordinates":[]}""",
            factory.createMultiPoint() to """{"type":"MultiPoint","coordinates":[]}""",
            factory.createMultiLineString() to """{"type":"MultiLineString","coordinates":[]}""",
            factory.createMultiPolygon() to """{"type":"MultiPolygon","coordinates":[]}""",
            factory.createGeometryCollection() to """{"type":"GeometryCollection","geometries":[]}""",
            factory.createMultiPoint(arrayOf(point, factory.createPoint())) to """{"type":"MultiPoint","coordinates":[[1,2]]}""",
            factory.createMultiPolygon(arrayOf(factory.createPolygon(), factory.createPolygon(ring)))
                to """{"type":"MultiPolygon","coordinates":[[],[[[0,0],[4,0],[4,4],[0,0]]]]}""",
            factory.createGeometryCollection(arrayOf(factory.createPoint(), point))
                to """{"type":"GeometryCollection","geometries":[{"type":"Point","coordinates":[]},{"type":"Point","coordinates":[1,2]}]}""",
        )
        for ((geometry, written) in geometries) assertEquals(listOf(written), geometries(frame(1, "geometry" to listOf(geometry))), "$geometry")
    }

    /** GeoJSON has no position that is not a number: a geometry with one is null. */
    @Test
    fun coordinatesThatAreNotFinite() {
        for (value in listOf(Double.NaN, Double.POSITIVE_INFINITY)) {
            val nowhere = factory.createPoint(Coordinate(value, 2.0))
            val line = factory.createLineString(arrayOf(Coordinate(1.0, 2.0), Coordinate(1.0, value)))
            for (geometry in listOf(nowhere, line, factory.createMultiPoint(arrayOf(point, nowhere)), factory.createGeometryCollection(arrayOf(point, line)))) {
                assertEquals(listOf("null"), geometries(frame(1, "geometry" to listOf(geometry))), "$geometry")
            }
            // the elevation alone is left out
            val elevations = factory.createLineString(arrayOf(Coordinate(1.0, 2.0, value), Coordinate(3.0, 4.0, 5.0)))
            assertEquals(listOf("""{"type":"LineString","coordinates":[[1,2],[3,4,5]]}"""), geometries(frame(1, "geometry" to listOf(elevations))))
        }
    }

    /** The elements of an array by their type; those that the reader makes of a property read again the same. */
    @Test
    fun arrays() {
        val values = arrayOf(1, 2.5, Double.NaN, null, true, "a \"text\"", arrayOf<Any?>("x", null), listOf(1, listOf("y")), Date(0))
        val array = """[1,2.5,null,null,true,"a \"text\"",["x",null],[1,["y"]],"1970-01-01T00:00:00Z"]"""
        assertEquals(listOf("""{"a":$array}"""), properties(frame(1, "a" to listOf(values))))

        for (elements in listOf("[]", """["x","","\"y\""]""", "[1,2.5]", "[null]", array, """[{"b":[1,"x"]},[{}]]""", """[{"":1,"b":2},{"":{"":[]}}]""")) {
            val text = """{"type": "FeatureCollection", "features": [{"type": "Feature", "properties": {"a": $elements}, "geometry": null}]}"""
            val read = GeoJSONDataFrame(text)
            assertEquals(listOf("""{"a":$elements}"""), properties(read))
            fun plain(value: Any?): Any? = if (value is Array<*>) value.map { plain(it) } else if (value is JsonValue) value.toJson() else value
            fun json(dataFrame: GeoJSONDataFrame) = plain(dataFrame.getValueAt(0, "a") as Array<*>)
            assertEquals(json(read), json(GeoJSONDataFrame(written(read))))
        }
    }

    /** A property by its type, as JSONDataFrameWriter; an object that the reader made of one read again the same. */
    @Test
    fun objectsListsAndMaps() {
        val values = mapOf(
            listOf(1, "x", null) to """[1,"x",null]""", mapOf("k" to listOf(1), "" to null) to """{"k":[1],"":null}""", arrayOf(mapOf("k" to 1)) to """[{"k":1}]""",
            intArrayOf(1, 2) to "[1,2]", arrayOf(doubleArrayOf(1.5, Double.NaN)) to "[[1.5,null]]", "" to "\"\"",
            // A path is an Iterable of paths, without end
            Path.of("x/y") to "\"x/y\"", listOf(Path.of("x")) to """["x"]""",
        )
        for ((value, written) in values) assertEquals(listOf("""{"a":$written}"""), properties(frame(1, "a" to listOf(value))))

        val read = GeoJSONDataFrame("""{"type": "Feature", "properties": {"a": {"b": [1, "x"], "": {}}}, "geometry": null}""")
        assertEquals(listOf("""{"a":{"b":[1,"x"],"":{}}}"""), properties(read))
        assertEquals(properties(read), properties(GeoJSONDataFrame(written(read))))
    }

    /** The export to a writer gives nothing back: the text is what it wrote, without a byte order mark, which JSON does not allow. */
    @Test
    fun toAWriter() {
        val frame = frame(1, "a" to listOf("x"), "geometry" to listOf(point))
        val stream = ByteArrayOutputStream()
        val result: Any = GeoJSONDataFrameExporter.exportGeoJSON(frame, OutputStreamWriter(stream, Charsets.UTF_8))
        assertEquals<Any>(Unit, result)
        val text = GeoJSONDataFrameExporter.exportGeoJSON(frame)
        assertEquals('{', text.first())
        assertEquals(text, stream.toString(Charsets.UTF_8))
    }

    /** GeoJSON is UTF-8 (RFC 8259, section 8.1), whatever the encoding of the platform: before Java 18 that of the system. */
    @Test
    fun utf8WhateverThePlatform() {
        val java = java.io.File(System.getProperty("java.home"), "bin/java").path
        val process = ProcessBuilder(java, "-Dfile.encoding=ISO-8859-1", "-cp", System.getProperty("java.class.path"), WriteAccents::class.java.name)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val written = process.inputStream.readBytes().toString(Charsets.UTF_8)
        assertEquals(0, process.waitFor())
        assertEquals("ISO-8859-1 \u00E9\u4E2D", written.lineSequence().first() + " " + GeoJSONDataFrame(written.substringAfter('\n')).getValueAt(0, "a"))
    }

    /** What [utf8WhateverThePlatform] runs in another Java: writes the encoding of the platform, then GeoJSON. */
    object WriteAccents {
        @JvmStatic
        fun main(args: Array<String>) {
            println(java.nio.charset.Charset.defaultCharset())
            ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, 0), listOf("a" to dataColumnOf(Any::class, listOf("\u00E9\u4E2D"))))
                // Not a PrintStream, which has an encoding of its own
                .writeGeoJson(System.out.buffered())
        }
    }

    private companion object {
        val LITERAL = Regex("""null|true|false|-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d+)?""")
    }
}
