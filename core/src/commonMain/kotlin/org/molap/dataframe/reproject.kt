/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.macrofocus.kts.geom.CoordinateSequence
import org.macrofocus.kts.geom.CoordinateSequenceFilter
import org.macrofocus.kts.geom.Geometry
import org.molap.geometry.CoordinateSystem

/**
 * A column [into] (the [column] itself by default) added or replaced with the geometries (JTS) of the [column], whose
 * coordinates are those of the system [from] (the longitudes and latitudes of WGS84 by default), reprojected into the
 * system [to], as GeoPandas' `to_crs`: `df.toCrs("geometry", CoordinateSystem.epsg(2056))`; their heights (Z) too
 * where they have some, through the datums and geoids of both ([CoordinateSystem.withGeoid]). Null where the geometry
 * is null. Computed when first read, and again after any change of the data frame.
 */
fun <R, C> DataFrame<R, C, *>.toCrs(
    column: C,
    to: CoordinateSystem,
    from: CoordinateSystem = CoordinateSystem.WGS84_DEGREES,
    into: C = column,
): DataFrame<R, C, Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    require(from.isSupported) { "The coordinates of ${from.name} cannot be converted: ${from.unsupported}" }
    require(to.isSupported) { "The coordinates of ${to.name} cannot be converted: ${to.unsupported}" }
    return withComputedColumn(into, Geometry::class) { df ->
        val geometries = geometriesOf(df, column)
        val result = arrayOfNulls<Any?>(geometries.size)
        // each row by itself: in parallel on the JVM
        inChunks(geometries.size, 256) { start, end -> for (i in start until end) result[i] = geometries[i]?.let { reproject(it, from, to) } }
        ObjectColumn<Geometry>(result, Geometry::class)
    }
}

/**
 * [toCrs] with the systems given as "EPSG:code" or as well-known texts ([CoordinateSystem.of]):
 * `df.toCrs("geometry", "EPSG:2056")`.
 */
fun <R, C> DataFrame<R, C, *>.toCrs(column: C, to: String, from: String = "EPSG:4326", into: C = column): DataFrame<R, C, Any?> =
    toCrs(column, CoordinateSystem.of(to), CoordinateSystem.of(from), into)

/**
 * A copy of the [geometry] with its coordinates of the system [from] reprojected into [to]: their heights (Z) too where
 * they have some, as heights of [from] and then of [to] (above their ellipsoids, or their geoids).
 */
fun reproject(geometry: Geometry, from: CoordinateSystem, to: CoordinateSystem): Geometry {
    val copy = geometry.copy()
    val point = DoubleArray(3)
    copy.apply(object : CoordinateSequenceFilter {
        override fun filter(seq: CoordinateSequence?, i: Int) {
            val z = if (seq!!.hasZ()) seq.getZ(i) else Double.NaN
            if (z.isNaN()) {
                from.transform(seq.getX(i), seq.getY(i), to, point)
            } else {
                from.transform(seq.getX(i), seq.getY(i), z, to, point)
                seq.setOrdinate(i, 2, point[2])
            }
            seq.setOrdinate(i, 0, point[0])
            seq.setOrdinate(i, 1, point[1])
        }

        override val isDone: Boolean get() = false
        override val isGeometryChanged: Boolean get() = true
    })
    return copy
}
