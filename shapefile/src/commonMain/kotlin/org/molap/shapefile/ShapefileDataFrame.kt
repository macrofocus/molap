/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.shapefile

import org.macrofocus.kts.geom.Coordinate
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.GeometryFactory
import org.macrofocus.kts.geom.LinearRing
import org.macrofocus.kts.geom.Polygon
import org.molap.dataframe.AbstractDataFrame
import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * The records of an ESRI Shapefile: the attributes of the dBase file (.dbf) and the shapes of the main file (.shp) in
 * a last "geometry" column, as [org.molap.geojson.GeoJSONDataFrame] has. Points, multipoints, polylines and polygons
 * are read, with or without Z and M values (which are dropped). [encoding] is the content of the .cpg file, ISO-8859-1
 * without one. [projection] is the content of the .prj file: the coordinates of its [coordinateSystem] are converted
 * to the longitudes and latitudes of WGS84; without one, or when the system is not supported
 * ([CoordinateSystem.isSupported]), they are taken as they are.
 *
 * @author Luc Girardin
 */
class ShapefileDataFrame(shp: ByteArray, dbf: ByteArray?, encoding: String? = null, projection: String? = null) : AbstractDataFrame<Int, String, Any?>() {
    override val isStill: Boolean get() = true
    /** The coordinate system of the .prj file, null without one (or when it is not understood). */
    val coordinateSystem: CoordinateSystem? = projection?.let { CoordinateSystem.parse(it) }

    /** The conversion of the coordinates, null when they are kept. */
    private val conversion: CoordinateSystem? = coordinateSystem?.takeIf { it.isSupported && !it.isWgs84 }
    private val converted = DoubleArray(2)

    private val geometries: List<Geometry?>
    private val attributes: List<Array<Any?>>
    private val labels: List<String>
    private val classes: List<KClass<out Any>>

    init {
        val shapes = readShapes(shp)
        val table = dbf?.let { readDbf(it, isUtf8(encoding)) }
        val names = table?.first?.map { it.name } ?: emptyList()
        val records = table?.second
        if (records != null && records.any { it == null }) {
            // A deleted record (null) leaves out its shape too, as GDAL does: the shapes that follow keep their own
            // attributes (they took those of the next record)
            val kept = records.indices.filter { records[it] != null }
            attributes = kept.map { records[it]!! }
            geometries = kept.map { shapes.getOrNull(it) } + (if (shapes.size > records.size) shapes.subList(records.size, shapes.size) else emptyList())
        } else {
            @Suppress("UNCHECKED_CAST")
            attributes = (records ?: emptyList()) as List<Array<Any?>>
            geometries = shapes
        }
        labels = names + GEOMETRY
        classes = (table?.first?.map { it.kotlinClass() } ?: emptyList()) + Geometry::class
    }

    override fun getRowClass(row: Int): KClass<*>? = Any::class

    override fun getColumnClass(column: String): KClass<out Any> = classes[columnIndex.getAddress(column)]

    override fun getValueAt(row: Int, column: String): Any? {
        val c = columnIndex.getAddress(column)
        return if (c == labels.size - 1) geometries.getOrNull(row) else attributes.getOrNull(row)?.get(c)
    }

    override val rowIndex: UniqueIndex<Int> by lazy(LazyThreadSafetyMode.PUBLICATION) { IntegerRangeUniqueIndex(0, maxOf(geometries.size, attributes.size) - 1) }
    override val columnIndex: UniqueIndex<String> by lazy(LazyThreadSafetyMode.PUBLICATION) { DefaultUniqueIndex(labels.toMutableList()) }

    private class Field(val name: String, val type: Char, val length: Int, val decimals: Int) {
        fun kotlinClass(): KClass<out Any> = when (type) {
            'N', 'F' -> if (decimals == 0 && length < 10) Int::class else Double::class
            'L' -> Boolean::class
            else -> String::class
        }
    }

    private class Reader(val bytes: ByteArray) {
        fun intBig(offset: Int) = ((bytes[offset].toInt() and 0xff) shl 24) or ((bytes[offset + 1].toInt() and 0xff) shl 16) or
            ((bytes[offset + 2].toInt() and 0xff) shl 8) or (bytes[offset + 3].toInt() and 0xff)

        fun intLittle(offset: Int) = ((bytes[offset + 3].toInt() and 0xff) shl 24) or ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or (bytes[offset].toInt() and 0xff)

        fun shortLittle(offset: Int) = ((bytes[offset + 1].toInt() and 0xff) shl 8) or (bytes[offset].toInt() and 0xff)

        fun doubleLittle(offset: Int): Double {
            var bits = 0L
            for (i in 7 downTo 0) bits = (bits shl 8) or (bytes[offset + i].toLong() and 0xff)
            return Double.fromBits(bits)
        }
    }

    private fun readShapes(shp: ByteArray): List<Geometry?> {
        val reader = Reader(shp)
        require(shp.size >= 100 && reader.intBig(0) == 9994) { "Not a Shapefile (.shp)" }
        val factory = GeometryFactory()
        val shapes = mutableListOf<Geometry?>()
        var offset = 100
        while (offset + 8 <= shp.size) {
            val length = reader.intBig(offset + 4) * 2
            val content = offset + 8
            if (content + length > shp.size || length < 4) break
            shapes.add(readShape(reader, content, factory))
            offset = content + length
        }
        return shapes
    }

    private fun readShape(reader: Reader, offset: Int, factory: GeometryFactory): Geometry? = when (reader.intLittle(offset)) {
        0 -> null
        1, 11, 21 -> factory.createPoint(coordinate(reader.doubleLittle(offset + 4), reader.doubleLittle(offset + 12)))
        8, 18, 28 -> {
            val count = reader.intLittle(offset + 36)
            factory.createMultiPointFromCoords(Array(count) { i ->
                coordinate(reader.doubleLittle(offset + 40 + 16 * i), reader.doubleLittle(offset + 48 + 16 * i))
            })
        }
        3, 13, 23 -> {
            val parts = parts(reader, offset)
            val lines = parts.filter { it.size >= 2 }.map { factory.createLineString(it) }
            if (lines.size == 1) lines[0] else factory.createMultiLineString(lines.toTypedArray())
        }
        5, 15, 25 -> polygon(parts(reader, offset), factory)
        else -> null
    }

    /** The point [x]/[y] of the file, as a longitude and a latitude of WGS84 when its coordinate system is converted. */
    private fun coordinate(x: Double, y: Double): Coordinate {
        val conversion = conversion ?: return Coordinate(x, y)
        conversion.toWgs84(x, y, converted)
        return Coordinate(converted[0], converted[1])
    }

    /** The parts of a polyline or polygon record: the points between the indices of the parts array. */
    private fun parts(reader: Reader, offset: Int): List<Array<Coordinate>> {
        val numParts = reader.intLittle(offset + 36)
        val numPoints = reader.intLittle(offset + 40)
        val points = offset + 44 + 4 * numParts
        return (0 until numParts).map { p ->
            val start = reader.intLittle(offset + 44 + 4 * p)
            val end = if (p + 1 < numParts) reader.intLittle(offset + 48 + 4 * p) else numPoints
            Array(maxOf(0, end - start)) { i ->
                coordinate(reader.doubleLittle(points + 16 * (start + i)), reader.doubleLittle(points + 16 * (start + i) + 8))
            }
        }
    }

    /**
     * A polygon from its rings: the clockwise rings are the shells, the counterclockwise ones the holes of the shell
     * containing them.
     */
    private fun polygon(rings: List<Array<Coordinate>>, factory: GeometryFactory): Geometry? {
        val shells = mutableListOf<Pair<LinearRing, MutableList<LinearRing>>>()
        val holes = mutableListOf<LinearRing>()
        for (points in rings) {
            if (points.size < 3) continue
            val closed = if (points.first() == points.last()) points else points + points.first()
            if (closed.size < 4) continue
            val ring = factory.createLinearRing(closed)
            if (signedArea(closed) <= 0) shells.add(ring to mutableListOf()) else holes.add(ring)
        }
        if (shells.isEmpty()) {
            // Some writers do not follow the orientation rule: then every ring is a shell
            holes.forEach { shells.add(it to mutableListOf()) }
            holes.clear()
        }
        for (hole in holes) {
            val point = hole.getCoordinateN(0)
            val shell = shells.firstOrNull { contains(it.first.coordinates, point) } ?: shells.first()
            shell.second.add(hole)
        }
        val polygons: List<Polygon> = shells.map { (shell, inner) -> factory.createPolygon(shell, inner.toTypedArray()) }
        return when (polygons.size) {
            0 -> null
            1 -> polygons[0]
            else -> factory.createMultiPolygon(polygons.toTypedArray())
        }
    }

    private fun signedArea(points: Array<Coordinate>): Double {
        var area = 0.0
        for (i in 0 until points.size - 1) area += points[i].x * points[i + 1].y - points[i + 1].x * points[i].y
        return area / 2
    }

    private fun contains(ring: Array<Coordinate>, point: Coordinate): Boolean {
        var inside = false
        var j = ring.size - 1
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[j]
            if ((a.y > point.y) != (b.y > point.y) && point.x < (b.x - a.x) * (point.y - a.y) / (b.y - a.y) + a.x) inside = !inside
            j = i
        }
        return inside
    }

    /** The fields and the records of the .dbf file, null for a deleted record. */
    private fun readDbf(dbf: ByteArray, utf8: Boolean): Pair<List<Field>, List<Array<Any?>?>> {
        val reader = Reader(dbf)
        val count = reader.intLittle(4)
        val headerLength = reader.shortLittle(8)
        val recordLength = reader.shortLittle(10)
        val fields = mutableListOf<Field>()
        var offset = 32
        while (offset + 32 <= headerLength && dbf[offset] != 0x0D.toByte()) {
            var nameEnd = offset
            while (nameEnd < offset + 11 && dbf[nameEnd] != 0.toByte()) nameEnd++
            val name = decode(dbf, offset, nameEnd, utf8).trim()
            fields.add(Field(name, (dbf[offset + 11].toInt() and 0xff).toChar(), dbf[offset + 16].toInt() and 0xff, dbf[offset + 17].toInt() and 0xff))
            offset += 32
        }
        val records = ArrayList<Array<Any?>?>(maxOf(0, count))
        val integers = BooleanArray(fields.size) { fields[it].kotlinClass() == Int::class }
        for (r in 0 until count) {
            val start = headerLength + r * recordLength
            if (start + recordLength > dbf.size) break
            if (dbf[start] == '*'.code.toByte()) {
                records.add(null)
                continue
            }
            var position = start + 1
            records.add(Array(fields.size) { f ->
                val field = fields[f]
                val end = position + field.length
                val value = value(field, integers[f], dbf, position, end, utf8)
                position = end
                value
            })
        }
        return fields to records
    }

    /**
     * The value of [field] in dbf[from, to): read from the bytes, without copying them nor making a list of their
     * characters (the numbers, most fields, without a string unless they have a fraction or an exponent).
     */
    private fun value(field: Field, integer: Boolean, dbf: ByteArray, from: Int, to: Int, utf8: Boolean): Any? {
        var a = from
        var b = to
        while (a < b && dbf[a] <= 0x20) a++
        while (b > a && dbf[b - 1] <= 0x20) b--
        if (a == b) return null
        if (field.type == 'N' || field.type == 'F') {
            if (integer) parseInt(dbf, a, b)?.let { return it }
            return decode(dbf, a, b, false).toDoubleOrNull()
        }
        val text = decode(dbf, a, b, utf8).trim()
        if (text.isEmpty()) return null
        return when (field.type) {
            'L' -> when (text.uppercase()) {
                "Y", "T" -> true
                "N", "F" -> false
                else -> null
            }
            else -> text
        }
    }

    /** An integer of ASCII digits with an optional sign in dbf[from, to), null when it is not one or exceeds Int. */
    private fun parseInt(dbf: ByteArray, from: Int, to: Int): Int? {
        var i = from
        val negative = dbf[i] == '-'.code.toByte()
        if (negative || dbf[i] == '+'.code.toByte()) i++
        if (i == to || to - i > 10) return null
        var value = 0L
        while (i < to) {
            val d = dbf[i] - '0'.code.toByte()
            if (d !in 0..9) return null
            value = value * 10 + d
            i++
        }
        if (negative) value = -value
        return if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else null
    }

    /** The text of bytes[from, to): UTF-8, or ISO-8859-1 (each byte a character). */
    private fun decode(bytes: ByteArray, from: Int, to: Int, utf8: Boolean): String =
        if (utf8) bytes.decodeToString(from, to) else CharArray(to - from) { (bytes[from + it].toInt() and 0xff).toChar() }.concatToString()

    companion object {
        /** The name of the column of the shapes. */
        const val GEOMETRY = "geometry"

        private fun isUtf8(encoding: String?) = encoding?.trim()?.uppercase()?.replace("-", "")?.let { it == "UTF8" } ?: false
    }
}
