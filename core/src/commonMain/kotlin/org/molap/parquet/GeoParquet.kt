/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.macrofocus.kts.geom.CoordinateSequence
import org.macrofocus.kts.geom.CoordinateSequenceFilter
import org.macrofocus.kts.geom.Geometry
import org.molap.geometry.CoordinateSystem

/**
 * A geometry column of a Parquet file, as GeoParquet (2.0, and the 1.x before it) and the GEOMETRY and GEOGRAPHY types
 * of Parquet describe it.
 *
 * @author Luc Girardin
 */
class GeoParquetColumn(
    val name: String,
    /**
     * The coordinate reference system as the file gives it: the `crs` of the Parquet GEOMETRY or GEOGRAPHY type (inline
     * PROJJSON, `EPSG:2056`, `srid:0`, `projjson:<key>`), else the PROJJSON of the `geo` metadata; null for none
     * (OGC:CRS84, the longitudes and latitudes of WGS84).
     */
    val crs: String?,
    /** Whether the file says that the coordinate reference system is undefined or unknown (`srid:0`, a null `crs`). */
    val isCrsUnknown: Boolean,
    /**
     * The coordinate system of [crs]: WGS84 without one, null when it is unknown or not understood (its coordinates are
     * then read as they are).
     */
    val coordinateSystem: CoordinateSystem?,
    /** How the edges are interpolated: `planar`, or `spherical`, `vincenty`, `thomas`, `andoyer` or `karney`. */
    val edges: String,
) {
    /**
     * The coordinate system the coordinates are converted from to the longitudes and latitudes of WGS84 when read, as
     * those of a Shapefile with its .prj; null when they are read as they are.
     */
    val conversion: CoordinateSystem? get() = coordinateSystem?.takeIf { it.isSupported && !it.isWgs84 }

    override fun toString(): String = "$name (${crs ?: "OGC:CRS84"}, $edges)"
}

/**
 * The GeoParquet metadata of the files: read from those of any writer, written as version [VERSION].
 *
 * @author Luc Girardin
 */
object GeoParquet {
    /** The version of the GeoParquet specification of the metadata written. */
    const val VERSION = "2.0.0"

    /** The algorithms of the edges of the GEOGRAPHY type of Parquet, by their number in its Thrift definition. */
    private val ALGORITHMS = listOf("spherical", "vincenty", "thomas", "andoyer", "karney")

    /**
     * The geometry columns of [file], by name: those of the GEOMETRY or GEOGRAPHY type of Parquet and those of the `geo`
     * metadata; for the files with neither, the binary columns named `geometry` or `geography` (WKB in longitudes and
     * latitudes, as GeoParquet 2.0 says of the files of the tools that predate these types).
     */
    fun columns(file: ParquetFile): Map<String, GeoParquetColumn> {
        val geo = file.metadata(ParquetKeys.GEO)?.let { runCatching { Json.parseToJsonElement(it).jsonObject["columns"] as? JsonObject }.getOrNull() }
        val candidates = file.columns.filter { !it.isList && it.physicalType == PhysicalType.BYTE_ARRAY && !ParquetColumn.isText(it.leaf) }
        val anyNative = candidates.any { it.leaf.logicalType.let { t -> t is LogicalType.GeometryType || t is LogicalType.GeographyType } }
        val result = LinkedHashMap<String, GeoParquetColumn>()
        for (column in candidates) {
            val logical = column.leaf.logicalType
            val metadata = geo?.get(column.name) as? JsonObject
            val compatible = geo == null && !anyNative && (column.name == "geometry" || column.name == "geography")
            if (logical !is LogicalType.GeometryType && logical !is LogicalType.GeographyType && metadata == null && !compatible) continue
            val parquetCrs = when (logical) {
                is LogicalType.GeometryType -> logical.crs
                is LogicalType.GeographyType -> logical.crs
                else -> null
            }?.takeIf { it.isNotBlank() }
            val geoCrs = metadata?.get("crs")
            val (crs, unknown, system) = when {
                parquetCrs != null -> resolve(parquetCrs, file)
                geoCrs is JsonObject -> Triple(geoCrs.toString(), false, CoordinateSystem.ofProjJson(geoCrs))
                geoCrs is JsonNull -> Triple(null, true, null)
                else -> Triple(null, false, CoordinateSystem.WGS84_DEGREES)
            }
            val edges = (metadata?.get("edges") as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: (logical as? LogicalType.GeographyType)?.let { ALGORITHMS.getOrNull(it.algorithm ?: 0) ?: "spherical" }
                ?: if (compatible && column.name == "geography") "spherical" else "planar"
            result[column.name] = GeoParquetColumn(column.name, crs, unknown, system, edges)
        }
        return result
    }

    /** The [crs] of a Parquet type, whether it says the system is unknown, and its coordinate system. */
    private fun resolve(crs: String, file: ParquetFile): Triple<String, Boolean, CoordinateSystem?> {
        val text = crs.trim()
        if (text.startsWith("{")) return Triple(crs, false, CoordinateSystem.ofProjJson(text))
        val colon = text.indexOf(':')
        if (colon > 0 && !text.contains('[')) {
            val authority = text.substring(0, colon).trim().lowercase()
            val code = text.substring(colon + 1).trim()
            return when (authority) {
                "projjson" -> Triple(crs, false, file.metadata(code)?.let { CoordinateSystem.ofProjJson(it) })
                "srid" -> if (code == "0") Triple(crs, true, null) else Triple(crs, false, epsg(code))
                "ogc" -> Triple(crs, false, if (code.uppercase() == "CRS84") CoordinateSystem.WGS84_DEGREES else null)
                "epsg" -> Triple(crs, false, epsg(code))
                else -> Triple(crs, false, null)
            }
        }
        // A well-known text, as some writers put there
        return Triple(crs, false, CoordinateSystem.parse(text))
    }

    private fun epsg(code: String): CoordinateSystem? = code.toIntOrNull()?.let { runCatching { CoordinateSystem.epsg(it) }.getOrNull() }

    /** [geometry] with its coordinates converted from [system] to the longitudes and latitudes of WGS84 (in place). */
    internal fun toWgs84(geometry: Geometry, system: CoordinateSystem): Geometry {
        val converted = DoubleArray(2)
        geometry.apply(object : CoordinateSequenceFilter {
            override fun filter(seq: CoordinateSequence?, i: Int) {
                seq ?: return
                val x = seq.getX(i)
                val y = seq.getY(i)
                if (x.isNaN() || y.isNaN()) return
                system.toWgs84(x, y, converted)
                seq.setOrdinate(i, CoordinateSequence.X, converted[0])
                seq.setOrdinate(i, CoordinateSequence.Y, converted[1])
            }

            override val isDone: Boolean get() = false
            override val isGeometryChanged: Boolean get() = true
        })
        return geometry
    }
}
