/*
 * Copyright (c) 2021 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geojson

import org.molap.units.Quantity
import org.macrofocus.kts.geom.*
import org.molap.dataframe.DataFrame
import org.molap.datetime.DateTimeTz
import org.molap.exporter.AbstractDataFrameWriter
import org.molap.exporter.JSONDataFrameWriter
import org.molap.json.tree.JsonValue
import java.io.IOException
import java.io.Writer
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.file.Path
import java.text.NumberFormat
import java.time.Instant
import java.util.*
import kotlin.reflect.KClass


/**
 * Writes the rows of a data frame as the features of a GeoJSON feature collection: the first column of geometries is
 * their geometry, the values of the other columns their properties (null values left out).
 *
 * @author Luc Girardin
 */
class GeoJSONDataFrameWriter(private val writer: Writer, newLine: String) : AbstractDataFrameWriter() {
    private val columnNames: MutableMap<Int, String>
    private val columnClass: MutableMap<Int, Class<*>>
    private val newLine: String
    private var row = 0
    private var column = 0
    private var geoColumn = -1
    private var inFeature = false
    private var valueWritten = false
    @Throws(IOException::class)
    override fun writeColumnName(name: String?, hasMore: Boolean) {
        columnNames[column] = name!!
        column++
    }

    override fun includeType(): Boolean {
        return true
    }

    @Throws(IOException::class)
    override fun writeType(name: KClass<*>, hasMore: Boolean) {
        columnClass[column] = name.java
        if (geoColumn < 0 && Geometry::class.java.isAssignableFrom(name.java)) {
            geoColumn = column
        }
        column++
    }

    @Throws(IOException::class)
    override fun <Row,Column,Value> writeCell(value: Any?, dataFrame: DataFrame<Row,Column,Value>, rowKey: Row, columnKey: Column) {
        if (!inFeature) {
            startFeature(if (geoColumn >= 0) geometry(dataFrame, rowKey) else null)
        }
        if (value != null && column != geoColumn) {
            // First of all, so that nothing is written of a value that fails
            val str = if (value is Date) {
                "\"" + dateToString(dataFrame, columnKey, value as Date?) + "\""
            } else {
                toJson(value)
            }
            if (valueWritten) {
                writer.write(", ")
                writer.write(newLine)
            }
            writer.write("\t\t\t\t\"" + JSONDataFrameWriter.quote(columnNames[column]) + "\": ")
            writer.write(str)
            valueWritten = true
        }
    }

    /** The geometry of a row; null if it cannot be read, so that the other cells of the row are written all the same. */
    private fun <Row,Column,Value> geometry(dataFrame: DataFrame<Row,Column,Value>, rowKey: Row): Geometry? {
        return try {
            dataFrame.getValueAt(rowKey, dataFrame.getColumnKey(geoColumn)) as Geometry?
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /** A feature has the member "geometry" always, null without one (RFC 7946, section 3.2). */
    @Throws(IOException::class)
    private fun startFeature(geometry: Geometry?) {
        // The first two rows are those of the names and of the types of the columns
        if (row > 2) {
            writer.write(",")
        }
        writer.write(newLine)
        writer.write("\t\t{")
        writer.write(newLine)
        writer.write("\t\t\t\"type\": \"Feature\",")
        writer.write(newLine)
        writer.write("\t\t\t\"geometry\": ")
        if (geometry != null) {
            write(writer, geometry)
        } else {
            writer.write("null")
        }
        writer.write(",")
        writer.write(newLine)
        writer.write("\t\t\t\"properties\": {")
        writer.write(newLine)
        inFeature = true
    }

    @Throws(IOException::class)
    private fun endFeature() {
        writer.write(newLine)
        writer.write("\t\t\t}")
        writer.write(newLine)
        writer.write("\t\t}")
        inFeature = false
    }

    /** A value by its type, as JSONDataFrameWriter: the objects that GeoJSONDataFrame left as JSON as they are. */
    @OptIn(ExperimentalStdlibApi::class)
    private fun toJson(value: Any?): String {
        return when (value) {
            null -> "null"
            is JsonValue -> value.toJson() ?: "null"
            is Number -> toJson(value)
            is Quantity<*> -> toJson(value.amount)
            is DateTimeTz -> "\"" + value.toISOString() + "\""
            is Boolean -> value.toString()
            // In UTC: its text depends on the time zone of the computer
            is Date -> "\"" + Instant.ofEpochMilli(value.time) + "\""
            is ByteArray -> "\"" + value.toHexString(format = HexFormat { number.prefix = "0x" }) + "\""
            is Array<*> -> elementsToJson(value.asList())
            is BooleanArray -> elementsToJson(value.asList())
            is CharArray -> elementsToJson(value.asList())
            is ShortArray -> elementsToJson(value.asList())
            is IntArray -> elementsToJson(value.asList())
            is LongArray -> elementsToJson(value.asList())
            is FloatArray -> elementsToJson(value.asList())
            is DoubleArray -> elementsToJson(value.asList())
            // An Iterable of paths, each of which has itself as its only element
            is Path -> "\"" + JSONDataFrameWriter.quote(value.toString()) + "\""
            is Iterable<*> -> elementsToJson(value)
            is Map<*, *> -> value.entries.associate { it.key.toString() to toJson(it.value) }
                .entries.joinToString(", ", "{", "}") { (name, json) -> "\"" + JSONDataFrameWriter.quote(name) + "\": " + json }
            else -> "\"" + JSONDataFrameWriter.quote(value.toString()) + "\""
        }
    }

    private fun elementsToJson(elements: Iterable<*>): String = elements.joinToString(", ", "[", "]") { toJson(it) }

    /** JSON has neither NaN nor the infinities; a big number beyond the range of Double is none of them. */
    private fun toJson(value: Number): String {
        return if (value.toDouble().isFinite() || value is BigDecimal || value is BigInteger) numberToString(value) else "null"
    }

    /** Writes a geometry in GeoJSON, `null` if one of its coordinates is not finite. */
    @Throws(IOException::class)
    fun write(output: Writer, geom: Geometry) {
        // A position is made of numbers: there is no GeoJSON of a geometry with NaN or an infinity
        if (geom.coordinates.orEmpty().any { !it.x.isFinite() || !it.y.isFinite() }) {
            output.append("null")
            return
        }
        val nf = NumberFormat.getInstance(Locale.ROOT)
        nf.isGroupingUsed = false
        nf.maximumFractionDigits = 6
        nf.minimumFractionDigits = 0
        if (geom is Point) {
            output.append("{\"type\":\"Point\",\"coordinates\":")
            write(output, nf, geom.coordinate)
            output.append("}")
            return
        } else if (geom is Polygon) {
            output.append("{\"type\":\"Polygon\",\"coordinates\":")
            write(output, nf, geom)
            output.append("}")
            return
        } else if (geom is LineString) {
            output.append("{\"type\":\"LineString\",\"coordinates\":")
            write(output, nf, geom.coordinateSequence)
            output.append("}")
            return
        } else if (geom is MultiPoint) {
            output.append("{\"type\":\"MultiPoint\",\"coordinates\":")
            write(output, nf, geom.coordinates)
            output.append("}")
            return
        } else if (geom is MultiLineString) {
            val v = geom
            output.append("{\"type\":\"MultiLineString\",\"coordinates\":[")
            for (i in 0 until v.numGeometries) {
                if (i > 0) {
                    output.append(',')
                }
                write(output, nf, v.getGeometryN(i).coordinates!!)
            }
            output.append("]}")
        } else if (geom is MultiPolygon) {
            val v = geom
            output.append("{\"type\":\"MultiPolygon\",\"coordinates\":[")
            for (i in 0 until v.numGeometries) {
                if (i > 0) {
                    output.append(',')
                }
                write(output, nf, v.getGeometryN(i) as Polygon)
            }
            output.append("]}")
        } else if (geom is GeometryCollection) {
            val v = geom
            output.append("{\"type\":\"GeometryCollection\",\"geometries\":[")
            for (i in 0 until v.numGeometries) {
                if (i > 0) {
                    output.append(',')
                }
                write(output, v.getGeometryN(i))
            }
            output.append("]}")
        } else {
            throw UnsupportedOperationException("unknown: $geom")
        }
    }

    /** The third number of a position, left out where it has none: NaN, also with a measure instead. */
    @Throws(IOException::class)
    private fun writeElevation(output: Writer, nf: NumberFormat, z: Double) {
        if (z.isFinite()) {
            output.write(','.code)
            output.write(nf.format(z))
        }
    }

    /** Writes a position, with its elevation if it has one. */
    @Throws(IOException::class)
    protected fun write(output: Writer, nf: NumberFormat, coord: Coordinate?) {
        output.write('['.code)
        // None for an empty point
        if (coord != null) {
            output.write(nf.format(coord.x))
            output.write(','.code)
            output.write(nf.format(coord.y))
            writeElevation(output, nf, coord.getZ())
        }
        output.write(']'.code)
    }

    /** Writes an array of positions. */
    @Throws(IOException::class)
    protected fun write(output: Writer, nf: NumberFormat, coordseq: CoordinateSequence?) {
        output.write('['.code)
        for (i in 0 until coordseq!!.size()) {
            if (i > 0) {
                output.write(','.code)
            }
            output.write('['.code)
            output.write(nf.format(coordseq.getOrdinate(i, 0)))
            output.write(','.code)
            output.write(nf.format(coordseq.getOrdinate(i, 1)))
            writeElevation(output, nf, coordseq.getZ(i))
            output.write(']'.code)
        }
        output.write(']'.code)
    }

    /** Writes an array of positions. */
    @Throws(IOException::class)
    protected fun write(output: Writer, nf: NumberFormat, coord: Array<Coordinate>) {
        output.write('['.code)
        for (i in coord.indices) {
            if (i > 0) {
                output.append(',')
            }
            write(output, nf, coord[i])
        }
        output.write(']'.code)
    }

    /** Writes the rings of a polygon, the exterior one first. */
    @Throws(IOException::class)
    protected fun write(output: Writer, nf: NumberFormat, p: Polygon) {
        output.write('['.code)
        val exteriorRing = p.exteriorRing
        if(exteriorRing != null && !exteriorRing.isEmpty) {
            write(output, nf, exteriorRing.coordinateSequence)
            for (i in 0 until p.getNumInteriorRing()) {
                output.append(',')
                write(output, nf, p.getInteriorRingN(i).coordinateSequence)
            }
        }
        output.write(']'.code)
    }

    @Throws(IOException::class)
    override fun nextColumn(hasMore: Boolean) {
        column++
    }

    @Throws(IOException::class)
    override fun nextRow() {
        if (row > 1) {
            // A feature without properties for a row without cells
            if (!inFeature) {
                startFeature(null)
            }
            endFeature()
        }
        column = 0
        row++
        valueWritten = false
    }

    @Throws(IOException::class)
    override fun close() {
        if (inFeature) {
            endFeature()
        }
        writer.write(newLine)
        writer.write("\t]")
        writer.write(newLine)
        writer.write("}")
        writer.close()
    }

    init {
        columnNames = HashMap()
        columnClass = HashMap()
        this.newLine = newLine
        writer.write("{")
        writer.write(newLine)
        writer.write("\t\"type\": \"FeatureCollection\",")
        writer.write(newLine)
        writer.write("\t\"features\": [")
    }
}
