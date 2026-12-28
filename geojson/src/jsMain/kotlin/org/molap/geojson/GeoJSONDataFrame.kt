/*
 * Copyright (c) 2021 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geojson

import org.molap.json.tree.*
import org.macrofocus.kts.geom.*
import org.molap.dataframe.AbstractDataFrame
import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

actual class GeoJSONDataFrame constructor(val root: JsonObject) : AbstractDataFrame<Int, String, Any?>() {
    override val isStill: Boolean get() = true
    private val geometryFactory: GeometryFactory = GeometryFactory()
    /** The property that each column is read from; the geometry, the last column, has none. */
    private val keys: Array<String>
    private val labels: Array<String>
    private val classes: Array<KClass<out Any>>
    private val array: JsonArray
    private var hasGeo = false

    actual constructor(json: String) : this(JsonFactory.parse<JsonObject>(json)) {
    }

    init {
        array = featuresOf(root)
        val keys = LinkedHashSet<String>()
        for (i in 0 until array.length()) {
            val feature: JsonObject = array.getObject(i)!!
            // The properties may be null
            val properties: JsonObject? = feature.objectOrNull("properties")
            if (properties != null) {
                for (key in properties.keys()) {
                    keys.add(key)
                }
            }
            if (!hasGeo) {
                hasGeo = feature.hasKey("geometry")
            }
        }
        if (hasGeo && "geometry" in keys) {
            // The property alone where no feature has a geometry
            hasGeo = (0 until array.length()).any { array.objectAt(it).objectOrNull("geometry") != null }
        }
        this.keys = keys.toTypedArray()
        this.labels = if (hasGeo) columnNames(keys).toTypedArray() else this.keys
        val classes : Array<KClass<out Any>?> = arrayOfNulls(labels.size)
        for (i in classes.indices) {
            classes[i] = Any::class
        }
        this.classes = classes.requireNoNulls()
        if (hasGeo) {
            classes[classes.size - 1] = Geometry::class
        }
    }

    actual override fun getRowClass(row: Int): KClass<*>? {
        return Any::class
    }

    actual override fun getColumnClass(column: String): KClass<out Any> {
        return classes[columnIndex.getAddress(column)]
    }

    actual override fun getValueAt(row: Int, column: String): Any? {
        return getValueAt(getRowAddress(row), getColumnAddress(column))
    }

    actual override val rowIndex: UniqueIndex<Int> by lazy { IntegerRangeUniqueIndex(0, array.length() - 1) }
    actual override val columnIndex: UniqueIndex<String> by lazy {
        val names = MutableList<String>(labels.size) { index ->
            labels[index]
        }
        DefaultUniqueIndex<String>(names)
    }

    actual fun getJsonGeometry(rowIndex: Int) : JsonObject? {
        // A feature without a geometry has a null one
        return array.getObject(rowIndex)!!.objectOrNull("geometry")
    }

    /**
     * The geometries parsed, each when first read ([NO_GEOMETRY] for none): they were parsed from the JSON again at
     * each read of a cell (each drawing of a map).
     */
    private val geometries: Array<Any?> by lazy { arrayOfNulls(array.length()) }

    actual fun getGeometry(rowIndex: Int) : Geometry? {
        val geometries = geometries
        if (rowIndex !in geometries.indices) return parseGeometryAt(rowIndex)
        val cached = geometries[rowIndex]
        if (cached != null) return if (cached === NO_GEOMETRY) null else cached as Geometry
        // Two threads may both parse it: the same geometry, either kept
        val geometry = parseGeometryAt(rowIndex)
        geometries[rowIndex] = geometry ?: NO_GEOMETRY
        return geometry
    }

    private fun parseGeometryAt(rowIndex: Int) : Geometry? {
        val jsonGeometry: JsonObject? = getJsonGeometry(rowIndex)
        if (jsonGeometry != null) {
            var geometry: Geometry? = null
            try {
                geometry = parseGeometry(jsonGeometry)
            } catch (e: IllegalArgumentException) {
                e.printStackTrace()
            }
            return geometry
        } else {
            return null
        }
    }

    /**
     * The value at the [rowIndex] and [columnIndex], from 0: a property of the feature, or its geometry in the last
     * column.
     */
    fun getValueAt(rowIndex: Int, columnIndex: Int): Any? {
        return try {
            if (hasGeo && columnIndex == labels.size - 1) {
                getGeometry(rowIndex)
            } else {
                val properties: JsonObject? = array.getObject(rowIndex)!!.objectOrNull("properties")
                if (properties != null && properties.hasKey(keys[columnIndex])) {
                    val value: JsonValue = properties.get(keys[columnIndex])
                    if (value.type === JsonType.NULL) {
                        null
                    } else if (value.type == JsonType.ARRAY) {
                        val array: JsonArray = value.asJsonArray()!!
                        val a = arrayOfNulls<Any>(array.length())
                        for (i in 0 until array.length()) {
                            a[i] = array.get(i)
                        }
                        a
                    } else {
                        value
                    }
                } else {
                    null
                }
            }
        } catch (e: JsonException) {
            e.printStackTrace()
            null
        }
    }

    /**
     * Parse all geometry types, including Point, LineString, Polygon, MultiPoing, MultiLineString, MultiPolygon
     *
     * @param obj
     *
     * @return null for an empty point or polygon, as RFC 7946 (section 3.1) lets it be read
     *
     * @throws IllegalArgumentException if it is malformed
     */
    private fun parseGeometry(obj: JsonObject): Geometry? {
        val type: String = obj.stringOrNull("type") ?: throw IllegalArgumentException("no type attribute")
        if (type.equals("Point", ignoreCase = true)) {
            return parsePoint(obj)
        } else if (type.equals("LineString", ignoreCase = true)) {
            return parseLineString(obj)
        } else if (type.equals("Polygon", ignoreCase = true)) {
            return parsePolygon(obj)
        } else if (type.equals("MultiPoint", ignoreCase = true)) {
            return parseMultiPoint(obj)
        } else if (type.equals("MultiLineString", ignoreCase = true)) {
            return parseMultiLineString(obj)
        } else if (type.equals("MultiPolygon", ignoreCase = true)) {
            return parseMultiPolygon(obj)
        } else if (type.equals("GeometryCollection", ignoreCase = true)) {
            return parseGeometryCollection(obj)
        }
        throw IllegalArgumentException(type)
    }

    /**
     * Parse Point
     *
     * @param obj
     *
     * @return
     */
    private fun parsePoint(obj: JsonObject): Point? {
        val c: JsonArray = obj.coordinates()
        return if (c.length() == 0) null else parseCoordinatePoint(c)
    }

    /**
     * Parse LineString
     *
     * @param obj
     *
     * @return
     */
    private fun parseLineString(obj: JsonObject): LineString {
        return parseCoordinateLineString(obj.coordinates())
    }

    /**
     * Parse Polygon
     *
     * @param obj
     *
     * @return
     */
    private fun parsePolygon(obj: JsonObject): Polygon? {
        return parseCoordinatePolygon(obj.coordinates())
    }

    /**
     * Parse MultiPoint, without its empty points
     *
     * @param obj
     *
     * @return
     */
    private fun parseMultiPoint(obj: JsonObject): MultiPoint {
        val c: JsonArray = obj.coordinates()
        val points = (0 until c.length()).map { c.arrayAt(it) }.filter { it.length() > 0 }.map { parseCoordinate(it) }
        return geometryFactory.createMultiPointFromCoords(points.toTypedArray())
    }

    /**
     * Parse MultiLineString
     *
     * @param obj
     *
     * @return
     */
    private fun parseMultiLineString(obj: JsonObject): MultiLineString {
        val c: JsonArray = obj.coordinates()
        val lines: Array<LineString?> = arrayOfNulls<LineString>(c.length())
        for (i in lines.indices) {
            lines[i] = parseCoordinateLineString(c.arrayAt(i))
        }
        return geometryFactory.createMultiLineString(lines.requireNoNulls())
    }

    /**
     * Parse MultiPolygon, without its empty polygons: the others are worth drawing
     *
     * @param obj
     *
     * @return
     */
    private fun parseMultiPolygon(obj: JsonObject): MultiPolygon {
        val _c: JsonArray = obj.coordinates()
        val polys: List<Polygon> = (0 until _c.length()).mapNotNull { parseCoordinatePolygon(_c.arrayAt(it)) }
        return geometryFactory.createMultiPolygon(polys.toTypedArray())
    }

    /**
     * Parse Box
     *
     * @param obj
     *
     * @return
     */
    private fun parseBox(obj: JsonObject): Envelope {
        val _pts: Array<Coordinate> = parseCoordinates(obj.getArray("coordinates")!!)
        if (_pts.size != 2) {
            throw IndexOutOfBoundsException()
        }
        return Envelope(_pts[0], _pts[1])
    }

    /**
     * Parse GeometryCollection, without its empty points and polygons
     *
     * @param obj
     *
     * @return
     */
    private fun parseGeometryCollection(obj: JsonObject): GeometryCollection {
        val _list: JsonArray = obj.arrayOrNull("members") ?: obj.arrayOrNull("geometries") ?: throw IllegalArgumentException("no geometries")
        val cols: List<Geometry> = (0 until _list.length()).mapNotNull { parseGeometry(_list.objectAt(it)) }
        return geometryFactory.createGeometryCollection(cols.toTypedArray())
    }

    /** A position: x, y, and its elevation where it has one; the numbers after it are left out. */
    private fun parseCoordinate(obj: JsonArray): Coordinate {
        if (obj.length() < 2) {
            throw IllegalArgumentException("Not enough coordinates")
        }
        return Coordinate(obj.numberAt(0), obj.numberAt(1), obj.elevation())
    }

    private fun parseCoordinates(obj: JsonArray): Array<Coordinate> {
        val cs: Array<Coordinate?> = arrayOfNulls<Coordinate>(obj.length())
        for (i in 0 until obj.length()) {
            cs[i] = parseCoordinate(obj.arrayAt(i))
        }
        return cs.requireNoNulls()
    }

    private fun parseCoordinatePoint(obj: JsonArray): Point {
        return geometryFactory.createPoint(parseCoordinate(obj))
    }

    private fun parseCoordinateLineString(obj: JsonArray): LineString {
        return geometryFactory.createLineString(parseCoordinates(obj))
    }

    private fun parseCoordinateLineRing(obj: JsonArray): LinearRing {
        return geometryFactory.createLinearRing(parseCoordinates(obj))
    }

    /** Null for one without a ring, or with an empty one around it. */
    private fun parseCoordinatePolygon(obj: JsonArray): Polygon? {
        if (obj.length() == 0) return null
        val _out: LinearRing = parseCoordinateLineRing(obj.arrayAt(0))
        val inners = Array(obj.length() - 1, {
            parseCoordinateLineRing(obj.arrayAt(it + 1))
        })
        val polygon = geometryFactory.createPolygon(_out, inners)
        return if (polygon.isEmpty) null else polygon
    }
}
