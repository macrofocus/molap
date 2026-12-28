/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.GeometryCollection
import org.macrofocus.kts.geom.LineString
import org.macrofocus.kts.geom.Point
import org.macrofocus.kts.geom.Polygon
import org.molap.geometry.CoordinateSystem
import kotlin.math.max
import kotlin.math.min

/**
 * Which cells a polygon puts its value into ([rasterize]).
 *
 * @author Luc Girardin
 */
enum class PolygonCells {
    /** The cells whose center is inside it (rasterio's rasterize, GDAL's default). */
    CENTERS,

    /** The cells it touches at all: those of its [CENTERS] and those its outline crosses (rasterio's all_touched). */
    TOUCHED,

    /** The cells it covers, each by the share of it covered (exact, as [coverage]): weights of its value. */
    COVERAGE,
}

/**
 * The [statistic] of the [values] of [geometries] (in [crs]; null, or empty, for none) in each cell of this grid,
 * row-major from the north and the west: of the [ZonalStatistic.COUNT] of the geometries in it (of
 * those with a value, when [values] are given), their [ZonalStatistic.SUM], [ZonalStatistic.MEAN],
 * [ZonalStatistic.MIN] or [ZonalStatistic.MAX]. A geometry with a NaN value is left out. A cell without any geometry
 * has a count of 0, and NaN for the others (as datashader).
 *
 * Each geometry puts its value once into each of its cells, taken in the coordinates of the grid (its vertices
 * projected, its edges straight there, as [coverage] takes them; a geometry in longitudes and latitudes beside a grid of
 * 0..360 degrees moved by a turn onto it):
 * - a point into the cell holding it (that to the east, or to the south, of an edge; on the outer edges of the grid,
 *   the cells along them), as datashader's points;
 * - a line into every cell it passes through, as rasterio's rasterize with all_touched;
 * - a polygon into the cells its [polygons] say: their centers inside it (holes are not inside), the cells it touches,
 *   or, weighted by the share of each it covers, the cells it covers: the count is then the sum of the shares, the sum
 *   that of the values by their shares and the mean their mean by the shares (a polygon over a fourth of a cell counts
 *   for a fourth there).
 *
 * @param crs the coordinate system of the geometries: null for longitudes and latitudes of WGS84; the [RasterGrid.Projected.crs]
 * of a projected grid (that object) for geometries in the coordinates of the grid, taken as they are (geometries made in
 * meters there, a buffer, without a round trip through longitudes and latitudes, which would move the vertices on the
 * antimeridian of a map of the world); any other system for geometries in its coordinates, transformed into the grid's
 */
fun RasterGrid.rasterize(
    geometries: List<Geometry?>,
    values: DoubleArray? = null,
    statistic: ZonalStatistic = ZonalStatistic.COUNT,
    polygons: PolygonCells = PolygonCells.CENTERS,
    crs: CoordinateSystem? = null,
): DoubleArray {
    require(statistic in RASTERIZATIONS) { "$statistic is not a statistic of rasterize (${RASTERIZATIONS.joinToString()})" }
    require(values != null || statistic == ZonalStatistic.COUNT) { "The $statistic of values, without values" }
    require(values == null || values.size == geometries.size) { "${values!!.size} values for ${geometries.size} geometries" }
    return Rasterizer(this, statistic, crs).run {
        for ((i, geometry) in geometries.withIndex()) {
            if (geometry == null || geometry.isEmpty) continue
            val value = values?.get(i) ?: 1.0
            if (value.isNaN()) continue
            add(i, geometry, value, polygons)
        }
        result()
    }
}

/** The raster of [RasterGrid.rasterize], a variable [name] with [attributes] in memory ([MemoryRaster]). */
suspend fun RasterGrid.rasterize(
    geometries: List<Geometry?>,
    values: DoubleArray?,
    statistic: ZonalStatistic,
    polygons: PolygonCells,
    name: String,
    attributes: Map<String, String> = emptyMap(),
    crs: CoordinateSystem? = null,
): Raster = MemoryRaster.of(this, rasterize(geometries, values, statistic, polygons, crs), name, attributes)

/** The statistics [rasterize] computes. */
val RASTERIZATIONS: Set<ZonalStatistic> = setOf(ZonalStatistic.COUNT, ZonalStatistic.SUM, ZonalStatistic.MEAN, ZonalStatistic.MIN, ZonalStatistic.MAX)

/** The cells of a grid the geometries put their values into, the statistic of the values per cell. */
private class Rasterizer(val grid: RasterGrid, val statistic: ZonalStatistic, crs: CoordinateSystem?) {
    private val geometry = GridGeometry(grid, crs)
    private val xEdges = geometry.xEdges
    private val yEdges = geometry.yEdges
    private val xCenters = geometry.xCenters
    private val yCenters = geometry.yCenters
    private val width = grid.width
    private val height = grid.height
    private val geographic = grid is RasterGrid.LonLat
    private val cells = width * height

    /** The weights (the count), the weighted sum, the minimum and the maximum of each cell. */
    private val weights = DoubleArray(cells)
    private val sums = if (statistic == ZonalStatistic.SUM || statistic == ZonalStatistic.MEAN) DoubleArray(cells) else null
    private val mins = if (statistic == ZonalStatistic.MIN) DoubleArray(cells) { Double.POSITIVE_INFINITY } else null
    private val maxs = if (statistic == ZonalStatistic.MAX) DoubleArray(cells) { Double.NEGATIVE_INFINITY } else null

    /** The last geometry (its index + 1) that put its value into each cell: each puts it once. */
    private val stamps = IntArray(cells)
    private var stamp = 0
    private var value = 0.0
    private val p = DoubleArray(2)

    private fun burn(row: Int, column: Int, weight: Double = 1.0) {
        if (row !in 0 until height || column !in 0 until width) return
        val cell = row * width + column
        if (stamps[cell] == stamp) return
        stamps[cell] = stamp
        weights[cell] += weight
        sums?.let { it[cell] += weight * value }
        mins?.let { if (value < it[cell]) it[cell] = value }
        maxs?.let { if (value > it[cell]) it[cell] = value }
    }

    fun add(index: Int, g: Geometry, value: Double, polygons: PolygonCells) {
        stamp = index + 1
        this.value = value
        // The polygons by their coverage, as a whole (the cells of each counted once)
        if (polygons == PolygonCells.COVERAGE && hasPolygon(g)) {
            val coverage = geometry.coverage(g)
            for (k in 0 until coverage.size) burn(coverage.rows[k], coverage.columns[k], coverage.fractions[k])
        }
        val shift = shiftOf(g)
        visit(g, polygons, shift)
    }

    private fun hasPolygon(g: Geometry): Boolean = when (g) {
        is Polygon -> !g.isEmpty
        is GeometryCollection -> (0 until g.numGeometries).any { hasPolygon(g.getGeometryN(it)) }
        else -> false
    }

    /** The turn moving a geometry beside a geographic grid (of 0..360 degrees) onto it, as [GridGeometry.rings] does. */
    private fun shiftOf(g: Geometry): Double = geometry.shiftOf(g.envelopeInternal)

    private fun visit(g: Geometry, polygons: PolygonCells, shift: Double) {
        when (g) {
            is Point -> point(g.x, g.y)
            is LineString -> line(g, shift)
            is Polygon -> when (polygons) {
                PolygonCells.CENTERS -> centers(g)
                PolygonCells.TOUCHED -> {
                    centers(g)
                    line(g.exteriorRing!!, shift)
                    for (k in 0 until g.getNumInteriorRing()) line(g.getInteriorRingN(k), shift)
                }
                // Done as a whole
                PolygonCells.COVERAGE -> {}
            }
            is GeometryCollection -> for (k in 0 until g.numGeometries) visit(g.getGeometryN(k), polygons, shift)
            else -> {}
        }
    }

    /** The coordinates of the grid of the point [x], [y] of a geometry (moved by [shift] on a geographic grid) in [p]. */
    private fun project(x: Double, y: Double, shift: Double) = geometry.toGrid(x, y, shift, p)

    private fun point(x: Double, y: Double) {
        val shift = if (!geographic || !geometry.lonLat) 0.0 else if (x < xEdges.first()) 360.0 else if (x > xEdges.last()) -360.0 else 0.0
        project(x, y, shift)
        val px = p[0]
        val py = p[1]
        if (px < xEdges.first() || px > xEdges.last() || py < yEdges.last() || py > yEdges.first()) return
        burn(geometry.rowOf(py), geometry.columnOf(px))
    }

    /** The cells [line] passes through, segment by segment. */
    private fun line(line: LineString, shift: Double) {
        val coordinates = line.coordinates
        if (coordinates.isEmpty()) return
        project(coordinates[0].x, coordinates[0].y, shift)
        var ax = p[0]
        var ay = p[1]
        if (coordinates.size == 1) {
            point(coordinates[0].x, coordinates[0].y)
            return
        }
        for (k in 1 until coordinates.size) {
            project(coordinates[k].x, coordinates[k].y, shift)
            val bx = p[0]
            val by = p[1]
            segment(ax, ay, bx, by)
            ax = bx
            ay = by
        }
    }

    /**
     * The cells the segment from ([ax], [ay]) to ([bx], [by]) passes through, from the cell of its first point within the
     * grid to that of its last, crossing an edge of a column or of a row at a time (both at a corner).
     */
    private fun segment(ax: Double, ay: Double, bx: Double, by: Double) {
        val dx = bx - ax
        val dy = by - ay
        // Clipped to the grid (Liang-Barsky): the part from t0 to t1
        var t0 = 0.0
        var t1 = 1.0
        fun clip(q: Double, r: Double): Boolean {
            // Within where q * t <= r
            if (q == 0.0) return r >= 0
            val t = r / q
            if (q < 0) {
                if (t > t1) return false
                if (t > t0) t0 = t
            } else {
                if (t < t0) return false
                if (t < t1) t1 = t
            }
            return true
        }
        val west = xEdges.first()
        val east = xEdges.last()
        val south = yEdges.last()
        val north = yEdges.first()
        if (!clip(-dx, ax - west) || !clip(dx, east - ax) || !clip(-dy, ay - south) || !clip(dy, north - ay)) return
        if (t0 > t1) return
        var column = geometry.columnOf(ax + t0 * dx)
        var row = geometry.rowOf(ay + t0 * dy)
        // Leaving the first cell westwards or northwards from its edge: the cell on that side
        if (dx < 0 && ax + t0 * dx == xEdges[column] && column > 0) column--
        if (dy > 0 && ay + t0 * dy == yEdges[row] && row > 0) row--
        burn(row, column)
        val stepX = if (dx > 0) 1 else -1
        // Rows go from the north: southwards is a row down
        val stepY = if (dy < 0) 1 else -1
        var guard = width + height + 2
        while (guard-- > 0) {
            val tx = when {
                dx > 0 -> (xEdges[column + 1] - ax) / dx
                dx < 0 -> (xEdges[column] - ax) / dx
                else -> Double.POSITIVE_INFINITY
            }
            val ty = when {
                dy < 0 -> (yEdges[row + 1] - ay) / dy
                dy > 0 -> (yEdges[row] - ay) / dy
                else -> Double.POSITIVE_INFINITY
            }
            val t = min(tx, ty)
            if (t >= t1) break
            if (tx <= ty) column += stepX
            if (ty <= tx) row += stepY
            if (column !in 0 until width || row !in 0 until height) break
            burn(row, column)
        }
    }

    /**
     * The cells whose center is inside [polygon] (even-odd over its rings: its holes are out), row by row: the crossings
     * of its edges with the line of the centers of the row, the centers after one crossing up to the next.
     */
    private fun centers(polygon: Polygon) {
        val rings = geometry.rings(polygon)
        if (rings.isEmpty()) return
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        for (ring in rings) for (y in ring.ys) {
            minY = min(minY, y); maxY = max(maxY, y)
        }
        val crossings = ArrayList<Double>()
        for (row in 0 until height) {
            val y = yCenters[row]
            if (y < minY || y > maxY) continue
            crossings.clear()
            for (ring in rings) {
                val xs = ring.xs
                val ys = ring.ys
                var j = xs.size - 1
                for (i in xs.indices) {
                    if ((ys[i] > y) != (ys[j] > y)) crossings += xs[i] + (y - ys[i]) * (xs[j] - xs[i]) / (ys[j] - ys[i])
                    j = i
                }
            }
            if (crossings.size < 2) continue
            crossings.sort()
            var k = 0
            while (k + 1 < crossings.size) {
                // The columns whose center is after the first crossing, up to the second
                var column = firstAfter(crossings[k])
                val to = crossings[k + 1]
                while (column < width && xCenters[column] <= to) {
                    burn(row, column)
                    column++
                }
                k += 2
            }
        }
    }

    /** The first column whose center is beyond [x] (the width when none is). */
    private fun firstAfter(x: Double): Int {
        var lo = 0
        var hi = width
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (xCenters[mid] > x) hi = mid else lo = mid + 1
        }
        return lo
    }

    fun result(): DoubleArray = DoubleArray(cells) { cell ->
        val w = weights[cell]
        when (statistic) {
            ZonalStatistic.COUNT -> w
            ZonalStatistic.SUM -> if (w > 0) sums!![cell] else Double.NaN
            ZonalStatistic.MEAN -> if (w > 0) sums!![cell] / w else Double.NaN
            ZonalStatistic.MIN -> if (w > 0) mins!![cell] else Double.NaN
            ZonalStatistic.MAX -> if (w > 0) maxs!![cell] else Double.NaN
            else -> Double.NaN
        }
    }
}
