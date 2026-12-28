/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import org.macrofocus.kts.geom.CoordinateSequence
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.GeometryCollection
import org.macrofocus.kts.geom.LineString
import org.macrofocus.kts.geom.Polygon
import kotlin.math.abs

/**
 * The area in square meters of the polygons of this geometry on the [ellipsoid] (WGS 84 by default), its coordinates
 * longitudes (x) and latitudes (y) in degrees and its edges geodesics: the area of Karney (Algorithms for geodesics,
 * 2013), by a port of GeographicLib's `PolygonArea`, as pyproj's `Geod(ellps="WGS84").geometry_area_perimeter` and
 * PROJ's `geod_polygonarea`. Equal to GeographicLib-Java within 1e-9 relatively (on the JVM, to the last bit); the
 * method itself is exact to the rounding of doubles.
 *
 * - A polygon: the area of its exterior ring less those of its holes, each ring measured in absolute value, so that
 *   rings oriented either way (clockwise or counter-clockwise, consistently or not) give the same positive area, which
 *   is pyproj's signed area in absolute value when its rings are consistently oriented (shapely's `orient`).
 * - A multipolygon, a collection: the sum of the areas of its parts.
 * - Points, lines and empty geometries: 0.
 *
 * A ring stands for the smaller of the two regions it divides the ellipsoid into (a polygon larger than half the
 * Earth is measured as the rest of it), as pyproj's in absolute value. Its edges may cross the antimeridian (179° to
 * −179°, or to 181°), and it may go around a pole, along it too (as Antarctica, with its edges at −90° from 180° to
 * −180°).
 *
 * Not kts-kotlin's `Geometry.geodesicArea()` (`org.macrofocus.kts`, Geography.kt), which is spherical: Chamberlain and
 * Duquette's area on the sphere of the mean radius of the Earth, 6 371 008.8 m. On the 176 states of 2019 larger than
 * 1000 km² (CShapes 2.0), the spherical areas are −0.65 % to +0.45 % from these (median +0.24 %): too much for areas
 * compared with those of pyproj or published. The two functions have the same name: import the one meant (this one
 * takes an ellipsoid).
 */
fun Geometry.geodesicArea(ellipsoid: Ellipsoid = Ellipsoid.WGS84): Double =
    areaOf(this, PolygonArea(ellipsoid.geodesic, polyline = false))

/**
 * The length in meters of this geometry on the [ellipsoid] (WGS 84 by default), its coordinates longitudes (x) and
 * latitudes (y) in degrees and its edges geodesics (GeographicLib's distances, accumulated in twice the precision of
 * doubles): the sum of the distances between the successive vertices of its lines and of the exterior rings of its
 * polygons, summed over the parts of multi-geometries and collections; 0 for points and empty geometries. As pyproj's
 * `Geod.geometry_length` (and the perimeter of its `geometry_area_perimeter`), which leave the holes of polygons out,
 * where JTS's and shapely's `length` count them in the plane: add the lengths of [org.macrofocus.kts.geom.Polygon.getInteriorRingN]
 * for those.
 *
 * Not kts-kotlin's `Geometry.geodesicLength()` (`org.macrofocus.kts`), which sums haversine distances on the sphere of
 * the mean radius of the Earth (within about 0.5 % of these).
 */
fun Geometry.geodesicLength(ellipsoid: Ellipsoid = Ellipsoid.WGS84): Double =
    lengthOf(this, PolygonArea(ellipsoid.geodesic, polyline = true))

private fun areaOf(geometry: Geometry, polygon: PolygonArea): Double = when (geometry) {
    is Polygon -> {
        var area = geometry.exteriorRing?.let { ringArea(it, polygon) } ?: 0.0
        for (i in 0 until geometry.getNumInteriorRing()) area -= ringArea(geometry.getInteriorRingN(i), polygon)
        area
    }
    // MultiPolygon, and any other collection
    is GeometryCollection -> {
        var area = 0.0
        for (i in 0 until geometry.numGeometries) area += areaOf(geometry.getGeometryN(i), polygon)
        area
    }
    else -> 0.0
}

/** The area of a ring in absolute value, its vertices all added (the closing one too), as pyproj adds them. */
private fun ringArea(ring: LineString, polygon: PolygonArea): Double {
    val sequence = ring.coordinateSequence ?: return 0.0
    polygon.clear()
    addVertices(sequence, polygon)
    return abs(polygon.compute(reverse = false, sign = true).area)
}

private fun lengthOf(geometry: Geometry, line: PolygonArea): Double = when (geometry) {
    // LinearRing too
    is LineString -> lineLength(geometry, line)
    // Its exterior ring, as pyproj
    is Polygon -> geometry.exteriorRing?.let { lineLength(it, line) } ?: 0.0
    is GeometryCollection -> {
        var length = 0.0
        for (i in 0 until geometry.numGeometries) length += lengthOf(geometry.getGeometryN(i), line)
        length
    }
    else -> 0.0
}

private fun lineLength(line: LineString, polyline: PolygonArea): Double {
    val sequence = line.coordinateSequence ?: return 0.0
    polyline.clear()
    addVertices(sequence, polyline)
    return polyline.compute().perimeter
}

private fun addVertices(sequence: CoordinateSequence, polygon: PolygonArea) {
    for (i in 0 until sequence.size()) polygon.addPoint(sequence.getY(i), sequence.getX(i))
}
