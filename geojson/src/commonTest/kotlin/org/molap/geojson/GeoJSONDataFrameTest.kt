/*
 * Copyright (c) 2021 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geojson

import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.Point
import org.molap.dataframe.DataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.json.tree.getString
import org.molap.sql.SqlContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GeoJSONDataFrameTest {
    @Test
    fun stringTest() {
        val dataFrame = DataFrame.readGeoJson(
            "{\n" +
                    "  \"type\": \"FeatureCollection\",\n" +
                    "  \"features\": []\n" +
                    "}"
        )

        assertEquals(0, dataFrame.columnCount)
        assertEquals(0, dataFrame.rowCount)
    }

    @Test
    fun simpleTest() {
        val dataFrame = DataFrame.readGeoJson(
            """
{ "type": "FeatureCollection",
  "features": [
    { "type": "Feature",
      "geometry": {"type": "Point", "coordinates": [102.0, 0.5]},
      "properties": {"prop0": "value0"}
      },
    { "type": "Feature",
      "geometry": {
        "type": "LineString",
        "coordinates": [
          [102.0, 0.0], [103.0, 1.0], [104.0, 0.0], [105.0, 1.0]
          ]
        },
      "properties": {
        "prop0": "value0",
        "prop1": 0.0
        }
      },
    { "type": "Feature",
       "geometry": {
         "type": "Polygon",
         "coordinates": [
           [ [100.0, 0.0], [101.0, 0.0], [101.0, 1.0],
             [100.0, 1.0], [100.0, 0.0] ]
           ]

       },
       "properties": {
         "prop0": "value0",
         "prop1": {"this": "that"}
         }
       }
    ]
  }            
        """
        )

        assertEquals(3, dataFrame.columnCount)
        assertEquals(3, dataFrame.rowCount)
    }

    /** The geometries are parsed once: the same one at each read, none for a feature without one. */
    @Test
    fun geometriesParsedOnce() {
        val dataFrame = GeoJSONDataFrame(
            """{ "type": "FeatureCollection", "features": [
                { "type": "Feature", "geometry": {"type": "Point", "coordinates": [102.0, 0.5]}, "properties": {"a": 1} },
                { "type": "Feature", "geometry": null, "properties": {"a": 2} } ] }"""
        )
        val first = dataFrame.getValueAt(0, "geometry")
        kotlin.test.assertNotNull(first)
        kotlin.test.assertSame(first, dataFrame.getValueAt(0, "geometry"))
        assertNull(dataFrame.getValueAt(1, "geometry"))
        assertNull(dataFrame.getGeometry(1))
    }

    private fun features(vararg features: String) = """{"type": "FeatureCollection", "features": [${features.joinToString()}]}"""

    private fun feature(geometry: String) = """{"type": "Feature", "properties": {}, "geometry": $geometry}"""

    /** The geometry read of each of the [geometries], as text; what was thrown instead where something was. */
    private fun read(geometries: Collection<String>): Map<String, String?> = geometries.associateWith { geometry ->
        try {
            val dataFrame = GeoJSONDataFrame(features(feature(geometry)))
            val value = dataFrame.getValueAt(0, "geometry") as Geometry?
            assertEquals(value, dataFrame.getGeometry(0))
            value?.toString()
        } catch (e: Throwable) {
            "threw $e"
        }
    }

    /** RFC 7946 (section 3.2) lets the properties be null: a row whose properties are all null. */
    @Test
    fun featuresWithoutProperties() {
        val point = """{"type": "Point", "coordinates": [1, 2]}"""
        for (without in listOf(""""properties": null, """, "", """"properties": [], """)) {
            val dataFrame = GeoJSONDataFrame(
                features("""{"type": "Feature", $without"geometry": $point}""", """{"type": "Feature", "properties": {"a": "x", "b": null}, "geometry": null}""")
            )
            assertEquals(listOf("a", "b", "geometry"), dataFrame.columns().toList(), without)
            assertEquals(listOf(null, null), listOf(dataFrame.getValueAt(0, "a"), dataFrame.getValueAt(0, "b")), without)
            assertEquals(2.0, (dataFrame.getValueAt(0, "geometry") as Point).y)
            assertEquals(listOf("x", null, null), dataFrame.columns().map { dataFrame.getValueAt(1, it) }, without)

            val alone = GeoJSONDataFrame(features("""{"type": "Feature", $without"geometry": null}"""))
            assertEquals(1, alone.rowCount)
            assertEquals(listOf("geometry"), alone.columns().toList())
            assertNull(alone.getValueAt(0, "geometry"))
            assertNull(alone.getJsonGeometry(0))
        }
        // a row too without either member
        val dataFrame = GeoJSONDataFrame(features("""{"type": "Feature"}""", """{"type": "Feature", "properties": {"a": 1}}"""))
        assertEquals(2, dataFrame.rowCount)
        assertEquals(listOf("a"), dataFrame.columns().toList())
        assertNull(dataFrame.getValueAt(0, "a"))
        assertNull(dataFrame.getGeometry(0))
    }

    /** A property that is called "geometry" too takes the place of no other column. */
    @Test
    fun propertyCalledGeometry() {
        val point = """{"type": "Point", "coordinates": [1, 2]}"""
        fun read(vararg features: Pair<String, String?>) = GeoJSONDataFrame(
            features(*features.map { (properties, geometry) -> """{"type": "Feature", "properties": {$properties}${geometry?.let { """, "geometry": $it""" } ?: ""}}""" }.toTypedArray())
        )
        fun rows(dataFrame: GeoJSONDataFrame) = dataFrame.rows().map { row -> dataFrame.columns().map { dataFrame.getValueAt(row, it)?.toString() } }.toList()

        val first = """"geometry": "text", "a": "x", "b": "y""""
        val middle = """"a": "x", "geometry": "text", "b": "y""""
        val last = """"a": "x", "b": "y", "geometry": "text""""
        for ((properties, names) in mapOf(first to listOf("geometry", "a", "b"), middle to listOf("a", "geometry", "b"), last to listOf("a", "b", "geometry"))) {
            val values = names.map { mapOf("geometry" to "text", "a" to "x", "b" to "y").getValue(it) }
            // no feature has a geometry: the property alone
            for (without in listOf("null", null)) {
                val dataFrame = read(properties to without, properties to without)
                assertEquals(names, dataFrame.columns().toList())
                assertEquals(listOf(values, values), rows(dataFrame))
                assertEquals(Any::class, dataFrame.getColumnClass("geometry"))
                assertNull(dataFrame.getGeometry(0))
            }
            // both
            val dataFrame = read(properties to "null", properties to point)
            assertEquals(names.map { if (it == "geometry") "geometry (2)" else it } + "geometry", dataFrame.columns().toList())
            assertEquals(listOf(values + null, values + "POINT (1 2)"), rows(dataFrame))
            assertEquals(listOf(Any::class, Geometry::class), listOf(dataFrame.getColumnClass("geometry (2)"), dataFrame.getColumnClass("geometry")))
        }
        val taken = read(""""geometry (2)": "x", "geometry": "text"""" to point)
        assertEquals(listOf("geometry (2)", "geometry (3)", "geometry"), taken.columns().toList())
        assertEquals(listOf(listOf<String?>("x", "text", "POINT (1 2)")), rows(taken))
    }

    /** A feature alone, without a collection, is a row. */
    @Test
    fun singleFeature() {
        val dataFrame = GeoJSONDataFrame("""{"type": "Feature", "properties": {"a": "x"}, "geometry": {"type": "Point", "coordinates": [1, 2]}}""")
        assertEquals(1, dataFrame.rowCount)
        assertEquals(listOf(0), dataFrame.rowIndex.keys().toList())
        assertEquals(listOf("a", "geometry"), dataFrame.columns().toList())
        assertEquals("x", dataFrame.getValueAt(0, "a"))
        assertEquals("Point", dataFrame.getJsonGeometry(0)?.getString("type"))
        assertEquals(1.0, (dataFrame.getValueAt(0, "geometry") as Point).x)
        assertEquals(1.0, (dataFrame.getGeometry(0) as Point).x)

        val empty = GeoJSONDataFrame("""{"type": "Feature", "properties": null, "geometry": null}""")
        assertEquals(1, empty.rowCount)
        assertEquals(listOf("geometry"), empty.columns().toList())
        assertNull(empty.getValueAt(0, "geometry"))
    }

    /** A geometry alone is a row with it. */
    @Test
    fun bareGeometry() {
        val geometries = mapOf(
            "Point" to """"coordinates": [1, 2]""",
            "MultiPoint" to """"coordinates": [[1, 2], [3, 4]]""",
            "LineString" to """"coordinates": [[1, 2], [3, 4]]""",
            "MultiLineString" to """"coordinates": [[[1, 2], [3, 4]]]""",
            "Polygon" to """"coordinates": [[[0, 0], [4, 0], [4, 4], [0, 0]]]""",
            "MultiPolygon" to """"coordinates": [[[[0, 0], [4, 0], [4, 4], [0, 0]]]]""",
            "GeometryCollection" to """"geometries": [{"type": "Point", "coordinates": [1, 2]}]""",
        )
        for ((type, members) in geometries) {
            val dataFrame = GeoJSONDataFrame("""{"type": "$type", $members}""")
            assertEquals(1, dataFrame.rowCount, type)
            assertEquals(listOf(0), dataFrame.rowIndex.keys().toList(), type)
            assertEquals(listOf("geometry"), dataFrame.columns().toList(), type)
            assertEquals(Geometry::class, dataFrame.getColumnClass("geometry"), type)
            assertEquals(type, dataFrame.getJsonGeometry(0)?.getString("type"))
            assertEquals(type, (dataFrame.getValueAt(0, "geometry") as Geometry).geometryType)
            assertEquals(type, dataFrame.getGeometry(0)?.geometryType)
        }
    }

    /** JSON that is no GeoJSON (the error of a service, a TopoJSON): refused at once, saying why. */
    @Test
    fun notGeoJson() {
        val texts = mapOf(
            """{"message": "missing search term 'q'"}""" to "without a type, its members [message]",
            """{}""" to "without a type",
            """{"type": "Topology", "objects": {}}""" to "\"Topology\"",
            """{"type": 400}""" to "without a type",
            """{"type": "FeatureCollection"}""" to "\"features\"",
            """{"type": "FeatureCollection", "features": null}""" to "\"features\"",
            """{"type": "FeatureCollection", "features": [null]}""" to "element 0",
            """[{"a": 1}]""" to "not an object",
            """"error"""" to "not an object",
            """null""" to "not an object",
        )
        val messages = texts.keys.associateWith { runCatching { GeoJSONDataFrame(it) }.exceptionOrNull() }
        for ((text, message) in texts) {
            val exception = messages[text]
            assertTrue(exception is IllegalArgumentException && message in exception.message!!, "$text: $exception in $messages")
        }
        // the features read without the type of the collection
        assertEquals(1, GeoJSONDataFrame("""{"features": [${feature("null")}]}""").rowCount)
    }

    /** RFC 7946 (section 3.1): empty coordinates may be read as null, as they are where there is no such geometry. */
    @Test
    fun emptyGeometries() {
        val geometries = mapOf(
            """{"type": "Point", "coordinates": []}""" to null,
            """{"type": "Polygon", "coordinates": []}""" to null,
            """{"type": "LineString", "coordinates": []}""" to "LINESTRING EMPTY",
            """{"type": "MultiPoint", "coordinates": []}""" to "MULTIPOINT EMPTY",
            """{"type": "MultiLineString", "coordinates": []}""" to "MULTILINESTRING EMPTY",
            """{"type": "MultiPolygon", "coordinates": []}""" to "MULTIPOLYGON EMPTY",
            """{"type": "GeometryCollection", "geometries": []}""" to "GEOMETRYCOLLECTION EMPTY",
            """{"type": "geometrycollection", "geometries": []}""" to "GEOMETRYCOLLECTION EMPTY",
        )
        assertEquals(geometries, read(geometries.keys))
    }

    /** The third number of a position is its elevation, whatever the geometry; those after it are left out. */
    @Test
    fun elevations() {
        val ring = "[[0, 0, 1], [4, 0, 2.5, 7], [4, 4], [0, 0, 1]]"
        val ringElevations = listOf(1.0, 2.5, null, 1.0)
        val geometries = mapOf(
            """{"type": "Point", "coordinates": [1, 2, 3]}""" to listOf(3.0),
            """{"type": "Point", "coordinates": [1, 2]}""" to listOf(null),
            """{"type": "Point", "coordinates": [1, 2, -3.5, 4, 5]}""" to listOf(-3.5),
            """{"type": "Point", "coordinates": [1, 2, null]}""" to listOf(null),
            """{"type": "MultiPoint", "coordinates": [[1, 2, 0], [3, 4], [5, 6, 7]]}""" to listOf(0.0, null, 7.0),
            """{"type": "LineString", "coordinates": [[1, 2, 3], [4, 5, 6, 7]]}""" to listOf(3.0, 6.0),
            """{"type": "MultiLineString", "coordinates": [[[1, 2, 3], [4, 5, 6]], [[1, 2], [3, 4]]]}""" to listOf(3.0, 6.0, null, null),
            """{"type": "Polygon", "coordinates": [$ring, $ring]}""" to ringElevations + ringElevations,
            """{"type": "MultiPolygon", "coordinates": [[$ring], [$ring]]}""" to ringElevations + ringElevations,
            """{"type": "GeometryCollection", "geometries": [{"type": "Point", "coordinates": [1, 2, 3]}, {"type": "Point", "coordinates": [1, 2]}]}"""
                to listOf(3.0, null),
        )
        assertEquals(geometries, geometries.keys.associateWith { geometry ->
            GeoJSONDataFrame(geometry).getGeometry(0)!!.coordinates!!.map { it.getZ().takeUnless { z -> z.isNaN() } }
        })
    }

    /** A malformed geometry is null, as one of an unknown type, rather than thrown out of the read of a cell. */
    @Test
    fun malformedGeometries() {
        val geometries = listOf(
            """{"type": "Circle", "coordinates": [1, 2]}""",
            """{"type": 1, "coordinates": [1, 2]}""",
            """{"coordinates": [1, 2]}""",
            """{}""",
            """[1, 2]""",
            """"POINT (1 2)"""",
            """{"type": "Point"}""",
            """{"type": "Point", "coordinates": null}""",
            """{"type": "Point", "coordinates": "12"}""",
            """{"type": "Point", "coordinates": {"x": 1, "y": 2}}""",
            """{"type": "Point", "coordinates": [1]}""",
            """{"type": "Point", "coordinates": [1, null]}""",
            """{"type": "Point", "coordinates": ["1", "2"]}""",
            """{"type": "Point", "coordinates": [[1, 2]]}""",
            """{"type": "MultiPoint", "coordinates": [1, 2]}""",
            """{"type": "MultiPoint", "coordinates": [[1, 2], [3]]}""",
            """{"type": "LineString"}""",
            """{"type": "LineString", "coordinates": [1, 2]}""",
            """{"type": "LineString", "coordinates": [[1, 2]]}""",
            """{"type": "LineString", "coordinates": [[1, 2], [], [3, 4]]}""",
            """{"type": "LineString", "coordinates": [[1, 2], [3]]}""",
            """{"type": "MultiLineString", "coordinates": [[1, 2], [3, 4]]}""",
            """{"type": "MultiLineString", "coordinates": [[[1, 2], [3, 4]], null]}""",
            """{"type": "Polygon"}""",
            """{"type": "Polygon", "coordinates": [[]]}""",
            """{"type": "Polygon", "coordinates": [null]}""",
            """{"type": "Polygon", "coordinates": [[0, 0], [4, 0], [4, 4], [0, 0]]}""",
            """{"type": "Polygon", "coordinates": [[[0, 0], [4, 0], [4, 4]]]}""",
            """{"type": "Polygon", "coordinates": [[[0, 0], [4], [4, 4], [0, 0]]]}""",
            """{"type": "Polygon", "coordinates": [[], [[0, 0], [4, 0], [4, 4], [0, 0]]]}""",
            """{"type": "MultiPolygon"}""",
            """{"type": "MultiPolygon", "coordinates": [[[0, 0], [4, 0], [4, 4], [0, 0]]]}""",
            """{"type": "MultiPolygon", "coordinates": [[[[0, 0], [4, 0], [4, 4], [0, 0]]], [[[0, 0], [4, 0], [4]]]]}""",
            """{"type": "GeometryCollection"}""",
            """{"type": "GeometryCollection", "coordinates": [[1, 2]]}""",
            """{"type": "GeometryCollection", "geometries": [{"type": "Point", "coordinates": [1, 2]}, null]}""",
            """{"type": "GeometryCollection", "geometries": [{"type": "Point", "coordinates": [1, 2]}, {"type": "Point", "coordinates": [1]}]}""",
        )
        assertEquals(geometries.associateWith { null }, read(geometries))
    }

    /** The empty points and polygons among the parts of a geometry are left out, the others kept. */
    @Test
    fun emptyParts() {
        val square = "[[[0, 0], [4, 0], [4, 4], [0, 4], [0, 0]]]"
        val geometries = mapOf(
            """{"type": "MultiPoint", "coordinates": [[1, 2], [], [3, 4]]}""" to "MULTIPOINT ((1 2), (3 4))",
            """{"type": "MultiLineString", "coordinates": [[[1, 2], [3, 4]], []]}""" to "MULTILINESTRING ((1 2, 3 4), EMPTY)",
            """{"type": "MultiPolygon", "coordinates": [[], $square, [[]]]}""" to "MULTIPOLYGON (((0 0, 4 0, 4 4, 0 4, 0 0)))",
            """{"type": "MultiPolygon", "coordinates": [[]]}""" to "MULTIPOLYGON EMPTY",
            """{"type": "Polygon", "coordinates": [[[0, 0], [4, 0], [4, 4], [0, 4], [0, 0]], []]}""" to "POLYGON ((0 0, 4 0, 4 4, 0 4, 0 0), EMPTY)",
            """{"type": "GeometryCollection", "geometries": [{"type": "Point", "coordinates": []}, {"type": "Polygon", "coordinates": $square}, {"type": "Polygon", "coordinates": []}]}"""
                to "GEOMETRYCOLLECTION (POLYGON ((0 0, 4 0, 4 4, 0 4, 0 0)))",
        )
        assertEquals(geometries, read(geometries.keys))
    }

    /** The elements of an array are values as the properties are, at any depth: they were those of the JSON tree, shown by class and address. */
    @Test
    fun arraysOfValues() {
        val dataFrame = GeoJSONDataFrame("""{"type": "FeatureCollection", "features": [{"type": "Feature", "properties": {"tags": ["a", null, "b"], "mixed": [1.5, true, ["c", 2.5]], "none": []}, "geometry": null}]}""")
        fun plain(value: Any?): Any? = if (value is Array<*>) value.map { plain(it) } else value
        assertEquals(listOf<Any?>("a", null, "b"), plain(dataFrame.getValueAt(0, "tags")))
        assertEquals(listOf<Any?>(1.5, true, listOf<Any?>("c", 2.5)), plain(dataFrame.getValueAt(0, "mixed")))
        assertEquals(emptyList<Any?>(), plain(dataFrame.getValueAt(0, "none")))
    }

    /** A file read once never changes: in SQL, the values of its columns tell their classes in a UNION. */
    @Test
    fun numbersInUnion() {
        val dataFrame = GeoJSONDataFrame(
            """{"type": "FeatureCollection", "features": [
                {"type": "Feature", "geometry": null, "properties": {"pop": 10}}, {"type": "Feature", "geometry": null, "properties": {"pop": 20.5}}]}""",
        )
        assertTrue(dataFrame.isStill)
        val sum = SqlContext().register("a", dataFrame).register("b", columnStoreOf("pop" to dataColumnOf(5))).execute("SELECT SUM(pop) AS s FROM (SELECT pop FROM a UNION ALL SELECT pop FROM b) u")
        assertEquals(35.5, sum.getValueAt(sum.rows().first(), "s"))
    }
}
