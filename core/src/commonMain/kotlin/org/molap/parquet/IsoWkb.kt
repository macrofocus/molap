/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteBuilder
import org.macrofocus.kts.geom.Coordinate
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.GeometryCollection
import org.macrofocus.kts.geom.LineString
import org.macrofocus.kts.geom.MultiLineString
import org.macrofocus.kts.geom.MultiPoint
import org.macrofocus.kts.geom.MultiPolygon
import org.macrofocus.kts.geom.Point
import org.macrofocus.kts.geom.Polygon

/**
 * Writes KTS geometries as ISO WKB, little-endian, as GeoParquet and the GEOMETRY type of Parquet mandate: Z
 * coordinates add 1000 to the type code, where the WKBWriter of JTS writes the EWKB flag of PostGIS. KTS's WKBReader
 * reads both.
 *
 * @author Luc Girardin
 */
object IsoWkb {
    /** The [geometry] as ISO WKB, with the elevations if a coordinate has one. */
    fun write(geometry: Geometry): ByteArray {
        val out = ByteBuilder(64)
        write(out, geometry, hasZ(geometry))
        return out.toByteArray()
    }

    /** Whether a coordinate of the [geometry] has an elevation. */
    fun hasZ(geometry: Geometry): Boolean = geometry.coordinates?.any { !it.z.isNaN() } ?: false

    /** The name of the type of [geometry] as in the `geometry_types` of the GeoParquet metadata. */
    fun typeName(geometry: Geometry): String {
        val name = when (geometry) {
            is Point -> "Point"
            is LineString -> "LineString"
            is Polygon -> "Polygon"
            is MultiPoint -> "MultiPoint"
            is MultiLineString -> "MultiLineString"
            is MultiPolygon -> "MultiPolygon"
            else -> "GeometryCollection"
        }
        return if (hasZ(geometry)) "$name Z" else name
    }

    /** The extent of geometries, grown coordinate by coordinate ([extend]); empty until a coordinate is met. */
    class Extent {
        /** The least x. */
        var xmin = Double.POSITIVE_INFINITY
        /** The greatest x. */
        var xmax = Double.NEGATIVE_INFINITY
        /** The least y. */
        var ymin = Double.POSITIVE_INFINITY
        /** The greatest y. */
        var ymax = Double.NEGATIVE_INFINITY
        /** The least z. */
        var zmin = Double.POSITIVE_INFINITY
        /** The greatest z. */
        var zmax = Double.NEGATIVE_INFINITY
        /** The least m. */
        var mmin = Double.POSITIVE_INFINITY
        /** The greatest m. */
        var mmax = Double.NEGATIVE_INFINITY

        /** The WKB codes of the types of the geometries met (with 1000 for Z, 2000 for M, 3000 for both). */
        val types = HashSet<Int>()

        /** Whether no coordinate was met. */
        val isEmpty: Boolean get() = xmin > xmax
        /** Whether a coordinate with a z was met. */
        val hasZ: Boolean get() = zmin <= zmax
        /** Whether a coordinate with an m was met. */
        val hasM: Boolean get() = mmin <= mmax
    }

    /**
     * Grows [extent] with the coordinates of the geometry in [wkb] (ISO WKB, or the EWKB of PostGIS), and adds its type.
     * Empty points (NaN coordinates) are left out. Throws on damaged data.
     */
    fun extend(wkb: ByteArray, extent: Extent) {
        Scanner(wkb, extent).geometry(top = true)
    }

    private class Scanner(private val b: ByteArray, private val extent: Extent) {
        private var p = 0
        private var little = true

        private fun int(): Int {
            require(p + 4 <= b.size) { "Truncated WKB" }
            val v = if (little) {
                (b[p].toInt() and 0xff) or ((b[p + 1].toInt() and 0xff) shl 8) or ((b[p + 2].toInt() and 0xff) shl 16) or ((b[p + 3].toInt() and 0xff) shl 24)
            } else {
                ((b[p].toInt() and 0xff) shl 24) or ((b[p + 1].toInt() and 0xff) shl 16) or ((b[p + 2].toInt() and 0xff) shl 8) or (b[p + 3].toInt() and 0xff)
            }
            p += 4
            return v
        }

        private fun double(): Double {
            require(p + 8 <= b.size) { "Truncated WKB" }
            var bits = 0L
            if (little) for (i in 7 downTo 0) bits = (bits shl 8) or (b[p + i].toLong() and 0xff)
            else for (i in 0 until 8) bits = (bits shl 8) or (b[p + i].toLong() and 0xff)
            p += 8
            return Double.fromBits(bits)
        }

        fun geometry(top: Boolean) {
            require(p < b.size) { "Truncated WKB" }
            little = b[p++].toInt() == 1
            val type = int()
            // EWKB flags, or the ISO thousands
            var z = type and 0x80000000.toInt() != 0
            var m = type and 0x40000000 != 0
            if (type and 0x20000000 != 0) int()
            val base = type and 0x0fffffff
            when (base / 1000) {
                1 -> z = true
                2 -> m = true
                3 -> { z = true; m = true }
            }
            val code = base % 1000
            if (top) extent.types += code + (if (z) 1000 else 0) + (if (m) 2000 else 0)
            when (code) {
                1 -> point(z, m)
                2 -> repeat(count()) { point(z, m) }
                3 -> repeat(count()) { repeat(count()) { point(z, m) } }
                4, 5, 6, 7 -> repeat(count()) { geometry(top = false) }
                else -> throw IllegalArgumentException("Unknown WKB type $type")
            }
        }

        private fun count(): Int = int().also { require(it in 0..(b.size - p)) { "Damaged WKB count $it" } }

        private fun point(z: Boolean, m: Boolean) {
            val x = double()
            val y = double()
            val zv = if (z) double() else Double.NaN
            val mv = if (m) double() else Double.NaN
            if (x.isNaN() || y.isNaN()) return
            val e = extent
            if (x < e.xmin) e.xmin = x
            if (x > e.xmax) e.xmax = x
            if (y < e.ymin) e.ymin = y
            if (y > e.ymax) e.ymax = y
            if (!zv.isNaN()) { if (zv < e.zmin) e.zmin = zv; if (zv > e.zmax) e.zmax = zv }
            if (!mv.isNaN()) { if (mv < e.mmin) e.mmin = mv; if (mv > e.mmax) e.mmax = mv }
        }
    }

    private fun write(out: ByteBuilder, geometry: Geometry, z: Boolean) {
        out.byte(1)
        val type = when (geometry) {
            is Point -> 1
            is LineString -> 2
            is Polygon -> 3
            is MultiPoint -> 4
            is MultiLineString -> 5
            is MultiPolygon -> 6
            is GeometryCollection -> 7
            else -> throw IllegalArgumentException("Unsupported geometry type ${geometry.geometryType}")
        }
        out.int(if (z) type + 1000 else type)
        when (geometry) {
            // An empty point has NaN coordinates
            is Point -> coordinate(out, geometry.coordinate ?: Coordinate(Double.NaN, Double.NaN, Double.NaN), z)
            is LineString -> coordinates(out, geometry.coordinates, z)
            is Polygon -> if (geometry.isEmpty) {
                out.int(0)
            } else {
                out.int(1 + geometry.getNumInteriorRing())
                coordinates(out, geometry.exteriorRing!!.coordinates, z)
                for (i in 0 until geometry.getNumInteriorRing()) coordinates(out, geometry.getInteriorRingN(i).coordinates, z)
            }
            is GeometryCollection -> {
                out.int(geometry.numGeometries)
                for (i in 0 until geometry.numGeometries) write(out, geometry.getGeometryN(i), z)
            }
        }
    }

    private fun coordinates(out: ByteBuilder, coordinates: Array<Coordinate>, z: Boolean) {
        out.int(coordinates.size)
        for (c in coordinates) coordinate(out, c, z)
    }

    private fun coordinate(out: ByteBuilder, c: Coordinate, z: Boolean) {
        out.long(c.x.toRawBits())
        out.long(c.y.toRawBits())
        if (z) out.long(c.z.toRawBits())
    }
}
