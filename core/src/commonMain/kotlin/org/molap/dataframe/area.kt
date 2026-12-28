/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.geometry.Ellipsoid
import org.molap.geometry.geodesicArea

/**
 * A column [into] added (or replaced) with the area of the geometry (JTS) of the [column] in each row, as GeoPandas'
 * `area`: `df.area("geometry", "area")`. If [geodesic] (the default), the geometries are in longitudes and latitudes
 * (degrees, as WGS84's, or as [toCrs] leaves them) and their areas are on the [ellipsoid], in square meters
 * ([geodesicArea]: pyproj's `Geod.geometry_area_perimeter`, the rings oriented either way); otherwise the areas are in
 * the plane of their coordinates, in their units squared (JTS's `area`, as GeoPandas' `area` itself, which is planar:
 * after [toCrs] into an equal-area system, for instance). 0 for points and lines, null where the geometry is null.
 * Computed when first read, and again after any change of the data frame.
 */
fun <R, C> DataFrame<R, C, *>.area(
    column: C,
    into: C,
    geodesic: Boolean = true,
    ellipsoid: Ellipsoid = Ellipsoid.WGS84,
): DataFrame<R, C, Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    return withComputedColumn(into, Double::class) { df ->
        val geometries = geometriesOf(df, column)
        val areas = DoubleArray(geometries.size)
        // each row by itself: in parallel on the JVM (a geodesic area costs an inverse problem per vertex)
        inChunks(geometries.size, 32) { from, to ->
            for (i in from until to) {
                val g = geometries[i] ?: continue
                areas[i] = if (geodesic) g.geodesicArea(ellipsoid) else g.area
            }
        }
        DoubleColumn(areas, NullMask.of(geometries.size) { geometries[it] == null })
    }
}
