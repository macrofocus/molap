/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.GeometryCollection
import org.macrofocus.kts.geom.LineString
import org.macrofocus.kts.geom.Envelope
import org.macrofocus.kts.geom.Polygon
import org.molap.geometry.CoordinateSystem
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The statistics of the cells of a raster within a polygon ([zonal]), each cell weighted by the share of it the polygon
 * covers (its coverage, exact) and, for the [MEAN], the [STDEV] and the [AREA], by its area too (the cells of a grid
 * of latitudes and longitudes shrink towards the poles); cells without a value left out. As exactextract computes them
 * (count, sum, min, max; mean, stdev and count with coverage_weight=area_spherical_m2 on a geographic grid, plain on a
 * projected one).
 *
 * Along a line (a LineString or MultiLineString), over the cells it crosses: the [COUNT] of the cells, the [AREA] the
 * length of the line over them (m), the [SUM] of their values (each cell once), the [MEAN] and the [STDEV] of their
 * values weighted by the length of the line in each, the [MIN] and the [MAX].
 *
 * @author Luc Girardin
 */
enum class ZonalStatistic {
    /** The number of cells, each counted by its coverage (along a line: the cells it crosses). */
    COUNT,

    /** The area of the cells covered (m²; along a line: its length over the cells, m). */
    AREA,

    /** The sum of the values, each by the coverage of its cell (a quantity per cell: people, tons). */
    SUM,

    /** The mean of the values, weighted by the coverage and area of their cells (a quantity per area: a temperature). */
    MEAN,
    MIN,
    MAX,

    /** The standard deviation of the values, weighted as the [MEAN]. */
    STDEV,
}

/**
 * The cells of a grid a polygon covers ([coverage]): their [rows] and [columns], the share of each the polygon covers
 * ([fractions], 0 to 1, in the coordinates of the grid) and their true [areas] (m²). For a line, the cells it crosses,
 * each once: [fractions] 1, [areas] the length of the line in them (m).
 *
 * @author Luc Girardin
 */
class Coverage(val rows: IntArray, val columns: IntArray, val fractions: DoubleArray, val areas: DoubleArray) {
    /** The number of cells. */
    val size: Int get() = rows.size
}

/**
 * The cells a geometry covers in runs: those of the columns from [starts] until [ends] of the [rows], the same part of each
 * ([fractions]).
 *
 * @author Luc Girardin
 */
internal class CoverageRuns(val rows: IntArray, val starts: IntArray, val ends: IntArray, val fractions: DoubleArray) {
    val size: Int get() = rows.size
}

/**
 * The cells of this grid [polygon] covers (a Polygon or MultiPolygon in longitudes and latitudes of WGS84, or in [crs] as
 * [zonal] takes it), and how much
 * of each, exactly: the polygon taken in the coordinates of the grid (its vertices projected, its edges straight there,
 * as exactextract takes them), clipped to each row of cells, then to each cell its outline crosses; the cells between
 * those inside or outside as a whole. For a LineString or MultiLineString (without polygons), the cells it crosses and
 * its length in each (its segments straight in the coordinates of the grid; the length of the part in a cell along a
 * great circle on a geographic grid, plain on a projected one); nothing for other geometries.
 */
fun RasterGrid.coverage(polygon: Geometry, crs: CoordinateSystem? = null): Coverage = GridGeometry(this, crs).coverage(polygon)

/**
 * The [statistics] of this raster at [indices] of its other dimensions within each of [polygons] (longitudes and
 * latitudes of WGS84; along a line for a LineString or MultiLineString; null, or a point, gives no cells): per
 * statistic, a value per polygon.
 * Without cells with a value, the count, the area and the sum are 0, the others NaN. The values are read once whole
 * when the raster has at most 8 million cells, else around each polygon.
 *
 * @param crs the coordinate system of the polygons, as [RasterGrid.rasterize] takes it: null for longitudes and
 * latitudes of WGS84; the [RasterGrid.Projected.crs] of a projected grid (that object) for polygons in the coordinates
 * of the grid, taken as they are (zones whose edges are those of cells stay so); any other system, transformed
 */
suspend fun Raster.zonal(
    polygons: List<Geometry?>,
    statistics: Collection<ZonalStatistic> = ZonalStatistic.entries,
    indices: Map<String, Int> = emptyMap(),
    crs: CoordinateSystem? = null,
): Map<ZonalStatistic, DoubleArray> {
    val geometry = GridGeometry(grid, crs)
    val result = statistics.associateWith { DoubleArray(polygons.size) }
    // Held in memory: the polygons in parallel, their cells read where they are, a run of them in a row after the other
    direct(indices)?.let { direct ->
        val at: (Int, Int) -> Double = direct::get
        inParallel(polygons.size, 16) { from, to ->
            val zone = RunStatistics(geometry, direct)
            for (p in from until to) {
                val polygon = polygons[p]
                val runs = polygon?.let { geometry.runs(it) }
                if (runs != null) zone.of(runs, statistics) { statistic, value -> result.getValue(statistic)[p] = value }
                // lines, or nothing
                else zonalOf(polygon?.let { geometry.lineCoverage(it) }, at, statistics) { statistic, value -> result.getValue(statistic)[p] = value }
            }
        }
        return result
    }
    val cells = RasterCells(this, indices)
    for ((p, polygon) in polygons.withIndex()) {
        val coverage = polygon?.let { geometry.coverage(it) }?.takeIf { it.size > 0 }
        val at = coverage?.let { cells.window(it.rows.min()..it.rows.max(), it.columns.min()..it.columns.max()) }
        zonalOf(coverage, at, statistics) { statistic, value -> result.getValue(statistic)[p] = value }
    }
    return result
}

/**
 * The [statistics] of this raster within each of [polygons] (as [zonal]) at each of the [steps] of [dimension] (one of
 * its [Raster.others], a time), the other dimensions at [indices]: per statistic, per step (from the first of
 * [steps]), a value per polygon. The coverage of each polygon is computed once; each step then costs a weighted pass
 * over the cells it covers, read for many steps at once ([readOver]).
 */
suspend fun Raster.zonalOver(
    dimension: String,
    polygons: List<Geometry?>,
    statistics: Collection<ZonalStatistic> = ZonalStatistic.entries,
    indices: Map<String, Int> = emptyMap(),
    steps: IntRange = 0 until size(dimension),
    crs: CoordinateSystem? = null,
): Map<ZonalStatistic, Array<DoubleArray>> {
    val geometry = GridGeometry(grid, crs)
    val coverages = polygons.map { polygon -> polygon?.let { geometry.coverage(it) }?.takeIf { it.size > 0 } }
    val result = statistics.associateWith { Array(steps.count()) { DoubleArray(polygons.size) } }
    // The polygons without cells: the same at every step
    for ((p, coverage) in coverages.withIndex()) {
        if (coverage == null) zonalOf(null, null, statistics) { statistic, value -> for (step in result.getValue(statistic)) step[p] = value }
    }
    val covered = coverages.indices.filter { coverages[it] != null }
    val regions = covered.map { p -> coverages[p]!!.let { it.rows.min()..it.rows.max() to it.columns.min()..it.columns.max() } }
    readOver(dimension, steps, indices, regions) { step, k, at ->
        val p = covered[k]
        zonalOf(coverages[p], at, statistics) { statistic, value -> result.getValue(statistic)[step][p] = value }
    }
    return result
}

/**
 * The [statistics] of the cells of [coverage] (none: null) whose values are [at] (row, column), handed to [out]: without
 * cells with a value, the count, the area and the sum are 0, the others NaN.
 */
private inline fun zonalOf(coverage: Coverage?, noinline at: ((Int, Int) -> Double)?, statistics: Collection<ZonalStatistic>, out: (ZonalStatistic, Double) -> Unit) {
    var count = 0.0
    var sum = 0.0
    var weights = 0.0
    var weighted = 0.0
    var min = Double.POSITIVE_INFINITY
    var max = Double.NEGATIVE_INFINITY
    var values: DoubleArray? = null
    var fractionsArea: DoubleArray? = null
    if (coverage != null && at != null && coverage.size > 0) {
        values = DoubleArray(coverage.size)
        fractionsArea = DoubleArray(coverage.size)
        for (i in 0 until coverage.size) {
            val v = at(coverage.rows[i], coverage.columns[i])
            values[i] = v
            if (v.isNaN()) continue
            val f = coverage.fractions[i]
            val w = f * coverage.areas[i]
            fractionsArea[i] = w
            count += f
            sum += v * f
            weights += w
            weighted += v * w
            if (v < min) min = v
            if (v > max) max = v
        }
    }
    val mean = if (weights > 0) weighted / weights else Double.NaN
    for (statistic in statistics) {
        out(
            statistic,
            when (statistic) {
                ZonalStatistic.COUNT -> count
                ZonalStatistic.AREA -> weights
                ZonalStatistic.SUM -> sum
                ZonalStatistic.MEAN -> mean
                ZonalStatistic.MIN -> if (min <= max) min else Double.NaN
                ZonalStatistic.MAX -> if (min <= max) max else Double.NaN
                ZonalStatistic.STDEV -> if (weights > 0 && values != null) {
                    var squares = 0.0
                    for (i in values.indices) if (!values[i].isNaN()) squares += fractionsArea!![i] * (values[i] - mean) * (values[i] - mean)
                    sqrt(squares / weights)
                } else Double.NaN
            },
        )
    }
}

/**
 * The statistics of the cells of [CoverageRuns] whose values are held in memory, as [zonalOf] gives them: the same sums in
 * the same order, without a list of the cells. For one thread.
 */
private class RunStatistics(private val geometry: GridGeometry, private val cells: DirectCells) {
    private val columnExtents = geometry.columnExtents
    private val rowExtents = geometry.rowExtents
    private val contiguous = cells.rowsContiguous
    private var count = 0.0
    private var sum = 0.0
    private var weights = 0.0
    private var weighted = 0.0
    private var min = 0.0
    private var max = 0.0
    private var mean = 0.0
    private var squares = 0.0

    inline fun of(runs: CoverageRuns, statistics: Collection<ZonalStatistic>, out: (ZonalStatistic, Double) -> Unit) {
        count = 0.0
        sum = 0.0
        weights = 0.0
        weighted = 0.0
        min = Double.POSITIVE_INFINITY
        max = Double.NEGATIVE_INFINITY
        inBlocks(0, runs.size, RUNS_BLOCK) { from, to -> add(runs, from, to) }
        mean = if (weights > 0) weighted / weights else Double.NaN
        for (statistic in statistics) {
            out(
                statistic,
                when (statistic) {
                    ZonalStatistic.COUNT -> count
                    ZonalStatistic.AREA -> weights
                    ZonalStatistic.SUM -> sum
                    ZonalStatistic.MEAN -> mean
                    ZonalStatistic.MIN -> if (min <= max) min else Double.NaN
                    ZonalStatistic.MAX -> if (min <= max) max else Double.NaN
                    ZonalStatistic.STDEV -> if (weights > 0) {
                        squares = 0.0
                        inBlocks(0, runs.size, RUNS_BLOCK) { from, to -> addSquares(runs, from, to) }
                        sqrt(squares / weights)
                    } else Double.NaN
                },
            )
        }
    }

    private fun add(runs: CoverageRuns, from: Int, to: Int) {
        val values = cells.values
        val widths = columnExtents
        var count = count
        var sum = sum
        var weights = weights
        var weighted = weighted
        var min = min
        var max = max
        for (k in from until to) {
            val row = runs.rows[k]
            val f = runs.fractions[k]
            val height = rowExtents[row]
            val start = cells.rowStart(row)
            for (c in runs.starts[k] until runs.ends[k]) {
                val v = if (contiguous) values[start + c] else cells[row, c]
                if (v.isNaN()) continue
                val w = f * (widths[c] * height)
                count += f
                sum += v * f
                weights += w
                weighted += v * w
                if (v < min) min = v
                if (v > max) max = v
            }
        }
        this.count = count
        this.sum = sum
        this.weights = weights
        this.weighted = weighted
        this.min = min
        this.max = max
    }

    private fun addSquares(runs: CoverageRuns, from: Int, to: Int) {
        val mean = mean
        var squares = squares
        for (k in from until to) {
            val row = runs.rows[k]
            val f = runs.fractions[k]
            val height = rowExtents[row]
            for (c in runs.starts[k] until runs.ends[k]) {
                val v = cells[row, c]
                if (!v.isNaN()) squares += f * (columnExtents[c] * height) * (v - mean) * (v - mean)
            }
        }
        this.squares = squares
    }
}

/** The runs of cells [RunStatistics] adds at a time. */
private const val RUNS_BLOCK = 64

/**
 * The values of the cells of a slice of a raster, as decoded (doubles): the slice read once whole when small, else
 * windows read as asked.
 *
 * @author Luc Girardin
 */
internal class RasterCells(private val raster: Raster, private val indices: Map<String, Int>) {
    private var whole: DoubleArray? = null

    /** The value of each cell (row, column) of the grid within [rows] and [columns]. */
    suspend fun window(rows: IntRange, columns: IntRange): (Int, Int) -> Double {
        val width = raster.width
        if (width.toLong() * raster.height <= WHOLE) {
            val values = whole ?: raster.window(indices, 0 until raster.height, 0 until width).also { whole = it }
            return { r, c -> values[r * width + c] }
        }
        val values = raster.window(indices, rows, columns)
        val count = columns.count()
        return { r, c -> values[(r - rows.first) * count + c - columns.first] }
    }

    companion object {
        /** The most cells read at once whole (64 MB of doubles). */
        const val WHOLE = 8_000_000L
    }
}

/**
 * A grid in its own coordinates (longitudes and latitudes, or the x and y of its coordinate system): the centers and
 * edges of its columns (from the west) and rows (from the north), the true area of its cells.
 *
 * The geometries put on it are in [crs]: longitudes and latitudes of WGS84 when null; when the [RasterGrid.Projected.crs]
 * of the grid (that object), its own coordinates, taken as they are; else coordinates of that system, transformed.
 *
 * @author Luc Girardin
 */
internal class GridGeometry(val grid: RasterGrid, crs: CoordinateSystem? = null) {
    val xCenters: DoubleArray = when (grid) {
        is RasterGrid.LonLat -> grid.longitudes
        is RasterGrid.Projected -> grid.xs
    }
    val yCenters: DoubleArray = when (grid) {
        is RasterGrid.LonLat -> grid.latitudes
        is RasterGrid.Projected -> grid.ys
    }
    private val geographic = grid is RasterGrid.LonLat

    /** Whether the geometries are in the coordinates of the grid already. */
    internal val asIs = crs != null && grid is RasterGrid.Projected && crs === grid.crs

    /** The system the geometries are transformed from (null: WGS84, or as they are). */
    private val source: CoordinateSystem? = if (asIs || crs?.isWgs84 == true) null else crs

    /** The system of the grid's coordinates. */
    private val target: CoordinateSystem by lazy(LazyThreadSafetyMode.PUBLICATION) { (grid as? RasterGrid.Projected)?.crs ?: CoordinateSystem.WGS84_DEGREES }

    /** Whether the geometries are in longitudes and latitudes, those beside a geographic grid moved by a turn onto it. */
    internal val lonLat: Boolean = !asIs && (source == null || source.isGeographic)

    /** The turn moving a geometry of [envelope] beside a geographic grid (of 0..360 degrees) onto it; else 0. */
    internal fun shiftOf(envelope: Envelope): Double =
        if (!geographic || !lonLat) 0.0
        else if (envelope.maxX < xEdges.first()) 360.0 else if (envelope.minX > xEdges.last()) -360.0 else 0.0

    /** The coordinates in the grid ([p]) of the point [x], [y] of a geometry, moved by [shift] onto a geographic grid. */
    internal fun toGrid(x: Double, y: Double, shift: Double, p: DoubleArray) {
        when {
            asIs -> {
                p[0] = x
                p[1] = y
            }
            source != null -> {
                source.transform(x, y, target, p)
                p[0] += shift
            }
            geographic -> {
                p[0] = x + shift
                p[1] = y
            }
            else -> (grid as RasterGrid.Projected).crs.fromWgs84(x, y, p)
        }
    }

    /** The steps between the centers of the columns and of the rows when equally spaced ([regularStep]), else NaN. */
    val xStep: Double = regularStep(xCenters)
    val yStep: Double = regularStep(yCenters)

    /** The fractional column of [x] (an index at the center of a cell, linear in between, as [fraction]). */
    fun columnFraction(x: Double): Double = if (xStep.isNaN()) fraction(xCenters, x) else (x - xCenters[0]) / xStep

    /** The fractional row of [y] (as [columnFraction]). */
    fun rowFraction(y: Double): Double = if (yStep.isNaN()) fraction(yCenters, y) else (y - yCenters[0]) / yStep

    /** The edges of the columns, ascending: half way between the centers, half a step beyond the outer ones. */
    val xEdges: DoubleArray = edges(xCenters)

    /** The edges of the rows, descending (from the north), within the poles on a geographic grid. */
    val yEdges: DoubleArray = edges(yCenters).let { e -> if (geographic) DoubleArray(e.size) { e[it].coerceIn(-90.0, 90.0) } else e }

    private fun edges(centers: DoubleArray): DoubleArray {
        val n = centers.size
        if (n == 1) return doubleArrayOf(centers[0] - 0.5, centers[0] + 0.5).let { if (yCenters === centers) it.reversedArray() else it }
        return DoubleArray(n + 1) { i ->
            when (i) {
                0 -> centers[0] - (centers[1] - centers[0]) / 2
                n -> centers[n - 1] + (centers[n - 1] - centers[n - 2]) / 2
                else -> (centers[i - 1] + centers[i]) / 2
            }
        }
    }

    /** The column whose edges hold [x] (the one to the east on an edge), clamped to the grid. */
    fun columnOf(x: Double): Int {
        var lo = 0
        var hi = xEdges.size - 2
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (xEdges[mid] <= x) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** The row whose edges hold [y] (the one to the south on an edge), clamped to the grid. */
    fun rowOf(y: Double): Int {
        var lo = 0
        var hi = yEdges.size - 2
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (yEdges[mid] >= y) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** The true area of the cell at [row], [column] (m²): on the sphere of WGS84's semi-major axis, as exactextract. */
    fun cellArea(row: Int, column: Int): Double = columnExtents[column] * rowExtents[row]

    /** What each column and each row bring to the area of their cells ([cellArea], their product). */
    val columnExtents: DoubleArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
        DoubleArray(xEdges.size - 1) { val dx = xEdges[it + 1] - xEdges[it]; if (geographic) EARTH_RADIUS * EARTH_RADIUS * dx * PI / 180 else dx }
    }
    val rowExtents: DoubleArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
        DoubleArray(yEdges.size - 1) { val top = yEdges[it]; val bottom = yEdges[it + 1]; if (geographic) abs(sin(top * PI / 180) - sin(bottom * PI / 180)) else top - bottom }
    }

    /** The rings of [geometry] (its polygons) in the coordinates of the grid: exteriors counterclockwise, holes clockwise. */
    internal fun rings(geometry: Geometry): List<Ring> {
        val polygons = ArrayList<Polygon>()
        fun collect(g: Geometry) {
            when (g) {
                is Polygon -> if (!g.isEmpty) polygons += g
                is GeometryCollection -> for (i in 0 until g.numGeometries) collect(g.getGeometryN(i))
                else -> {}
            }
        }
        collect(geometry)
        val result = ArrayList<Ring>()
        val p = DoubleArray(2)
        for (polygon in polygons) {
            val parts = listOf<LineString>(polygon.exteriorRing!!) + List(polygon.getNumInteriorRing()) { polygon.getInteriorRingN(it) }
            // A part of a geographic grid's polygon moved by a turn to lie over the grid (a grid of 0..360 degrees)
            val shift = shiftOf(polygon.envelopeInternal)
            for ((k, line) in parts.withIndex()) {
                val coordinates = line.coordinates
                // Without the closing point
                val n = if (coordinates.size > 1 && coordinates.first().equals2D(coordinates.last())) coordinates.size - 1 else coordinates.size
                if (n < 3) continue
                val xs = DoubleArray(n)
                val ys = DoubleArray(n)
                for (i in 0 until n) {
                    val c = coordinates[i]
                    toGrid(c.x, c.y, shift, p)
                    xs[i] = p[0]
                    ys[i] = p[1]
                }
                val ring = Ring(xs, ys)
                val area = ring.signedArea()
                // The exterior counterclockwise (positive), the holes clockwise (negative)
                if ((k == 0 && area < 0) || (k > 0 && area > 0)) ring.reverse()
                result += ring
            }
        }
        return result
    }

    fun coverage(geometry: Geometry): Coverage {
        val runs = runs(geometry) ?: return lineCoverage(geometry)
        val size = (0 until runs.size).sumOf { runs.ends[it] - runs.starts[it] }
        val rows = IntArray(size)
        val columns = IntArray(size)
        val fractions = DoubleArray(size)
        var i = 0
        for (k in 0 until runs.size) for (c in runs.starts[k] until runs.ends[k]) {
            rows[i] = runs.rows[k]
            columns[i] = c
            fractions[i++] = runs.fractions[k]
        }
        return Coverage(rows, columns, fractions, DoubleArray(size) { cellArea(rows[it], columns[it]) })
    }

    /** The cells of [coverage] in runs, row by row; null for a geometry without polygons. */
    fun runs(geometry: Geometry): CoverageRuns? {
        val rings = rings(geometry)
        val rows = IntBuffer()
        val starts = IntBuffer()
        val ends = IntBuffer()
        val fractions = DoubleBuffer()
        if (rings.isEmpty()) return null
        var minX = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        for (ring in rings) for (i in ring.xs.indices) {
            minX = minOf(minX, ring.xs[i]); maxX = maxOf(maxX, ring.xs[i])
            minY = minOf(minY, ring.ys[i]); maxY = maxOf(maxY, ring.ys[i])
        }
        if (maxX <= xEdges.first() || minX >= xEdges.last() || maxY <= yEdges.last() || minY >= yEdges.first()) {
            return CoverageRuns(IntArray(0), IntArray(0), IntArray(0), DoubleArray(0))
        }
        val firstColumn = columnOf(minX)
        val lastColumn = columnOf(maxX)
        val boundary = BooleanArray(lastColumn - firstColumn + 1)
        // in small methods, which a JIT compiles soon: one of them all took it longer than the polygons of a map
        inBlocks(rowOf(maxY), rowOf(minY) + 1, 8) { from, to ->
            for (row in from until to) if (yEdges[row] > yEdges[row + 1]) {
                val band = band(rings, yEdges[row], yEdges[row + 1])
                if (band.isNotEmpty()) {
                    boundary.fill(false)
                    for (ring in band) crossed(ring, yEdges[row], yEdges[row + 1], firstColumn, boundary)
                    var column = firstColumn
                    while (column <= lastColumn) {
                        val end = if (boundary[column - firstColumn]) column + 1 else endOfRun(boundary, column - firstColumn) + firstColumn
                        val fraction = if (boundary[column - firstColumn]) fractionOf(band, row, column)
                            // cells the outline does not cross: all inside, or all outside
                            else if (inside(band, (xEdges[column] + xEdges[column + 1]) / 2, (yEdges[row] + yEdges[row + 1]) / 2)) 1.0 else 0.0
                        if (fraction > 1e-12) {
                            rows.add(row)
                            starts.add(column)
                            ends.add(end)
                            fractions.add(fraction)
                        }
                        column = end
                    }
                }
            }
        }
        return CoverageRuns(rows.toArray(), starts.toArray(), ends.toArray(), fractions.toArray())
    }

    /** The polygon of the [rings] within a row of cells, from [bottom] to [top]. */
    private fun band(rings: List<Ring>, top: Double, bottom: Double): List<Ring> {
        val band = ArrayList<Ring>(rings.size)
        for (ring in rings) ring.clip(AXIS_Y, bottom, true)?.clip(AXIS_Y, top, false)?.let { band.add(it) }
        return band
    }

    /**
     * Marks in [boundary] (from [firstColumn] on) the cells the outline of the [ring] crosses within the row from [bottom]
     * to [top] (its edges along the edges of the row aside).
     */
    private fun crossed(ring: Ring, top: Double, bottom: Double, firstColumn: Int, boundary: BooleanArray) {
        val lastColumn = firstColumn + boundary.size - 1
        val n = ring.xs.size
        for (i in 0 until n) {
            val j = if (i + 1 == n) 0 else i + 1
            val ya = ring.ys[i]
            val yb = ring.ys[j]
            if (ya == yb && (ya == top || ya == bottom)) continue
            val from = columnOf(minOf(ring.xs[i], ring.xs[j])).coerceIn(firstColumn, lastColumn)
            val to = columnOf(maxOf(ring.xs[i], ring.xs[j])).coerceIn(firstColumn, lastColumn)
            for (c in from..to) boundary[c - firstColumn] = true
        }
    }

    /** The first cell marked in [boundary] after [from], its size if none is. */
    private fun endOfRun(boundary: BooleanArray, from: Int): Int {
        var end = from + 1
        while (end < boundary.size && !boundary[end]) end++
        return end
    }

    /** The part of the cell at [row], [column] within the [band] of its row: the band clipped to the cell. */
    private fun fractionOf(band: List<Ring>, row: Int, column: Int): Double {
        val west = xEdges[column]
        val east = xEdges[column + 1]
        var area = 0.0
        for (ring in band) ring.clip(AXIS_X, west, true)?.clip(AXIS_X, east, false)?.let { area += it.signedArea() }
        return (area / ((east - west) * (yEdges[row] - yEdges[row + 1]))).coerceIn(0.0, 1.0)
    }

    /**
     * The cells the lines of [geometry] (its LineStrings, not the rings of its polygons) cross and the length of the
     * lines in each (m), each cell once.
     */
    fun lineCoverage(geometry: Geometry): Coverage {
        val lines = ArrayList<LineString>()
        fun collect(g: Geometry) {
            when (g) {
                is LineString -> if (!g.isEmpty) lines += g
                is GeometryCollection -> for (i in 0 until g.numGeometries) collect(g.getGeometryN(i))
                else -> {}
            }
        }
        collect(geometry)
        // The length in each cell (row * width + column), in the order they are crossed
        val lengths = LinkedHashMap<Long, Double>()
        val width = xCenters.size.toLong()
        val p = DoubleArray(2)
        for (line in lines) {
            val coordinates = line.coordinates
            if (coordinates.size < 2) continue
            // A line of a geographic grid moved by a turn to lie over the grid (a grid of 0..360 degrees)
            val shift = shiftOf(line.envelopeInternal)
            fun at(k: Int) {
                val c = coordinates[k]
                toGrid(c.x, c.y, shift, p)
            }
            at(0)
            var ax = p[0]
            var ay = p[1]
            for (k in 1 until coordinates.size) {
                at(k)
                val bx = p[0]
                val by = p[1]
                segmentCells(ax, ay, bx, by) { row, column, from, to ->
                    val x0 = ax + from * (bx - ax)
                    val y0 = ay + from * (by - ay)
                    val x1 = ax + to * (bx - ax)
                    val y1 = ay + to * (by - ay)
                    val length = if (geographic) greatCircle(x0, y0, x1, y1) else hypot(x1 - x0, y1 - y0)
                    if (length > 0) {
                        val key = row * width + column
                        lengths[key] = (lengths[key] ?: 0.0) + length
                    }
                }
                ax = bx
                ay = by
            }
        }
        val rows = IntArray(lengths.size)
        val columns = IntArray(lengths.size)
        val areas = DoubleArray(lengths.size)
        for ((i, entry) in lengths.entries.withIndex()) {
            rows[i] = (entry.key / width).toInt()
            columns[i] = (entry.key % width).toInt()
            areas[i] = entry.value
        }
        return Coverage(rows, columns, DoubleArray(lengths.size) { 1.0 }, areas)
    }

    /**
     * The cells the segment from ([ax], [ay]) to ([bx], [by]) (in the coordinates of the grid) passes through, in order,
     * each with the part of the segment in it (from [out]'s from to its to, 0 at a, 1 at b): clipped to the grid, then
     * crossing an edge of a column or of a row at a time (both at a corner).
     */
    internal inline fun segmentCells(ax: Double, ay: Double, bx: Double, by: Double, out: (row: Int, column: Int, from: Double, to: Double) -> Unit) {
        val dx = bx - ax
        val dy = by - ay
        // Clipped to the grid (Liang-Barsky): the part from t0 to t1
        var t0 = 0.0
        var t1 = 1.0
        val west = xEdges.first()
        val east = xEdges.last()
        val south = yEdges.last()
        val north = yEdges.first()
        for (k in 0 until 4) {
            // Within where q * t <= r
            val q = when (k) { 0 -> -dx; 1 -> dx; 2 -> -dy; else -> dy }
            val r = when (k) { 0 -> ax - west; 1 -> east - ax; 2 -> ay - south; else -> north - ay }
            if (q == 0.0) {
                if (r < 0) return
                continue
            }
            val t = r / q
            if (q < 0) {
                if (t > t1) return
                if (t > t0) t0 = t
            } else {
                if (t < t0) return
                if (t < t1) t1 = t
            }
        }
        if (t0 >= t1) return
        val width = xCenters.size
        val height = yCenters.size
        var column = columnOf(ax + t0 * dx)
        var row = rowOf(ay + t0 * dy)
        // Leaving the first cell westwards or northwards from its edge: the cell on that side
        if (dx < 0 && ax + t0 * dx == xEdges[column] && column > 0) column--
        if (dy > 0 && ay + t0 * dy == yEdges[row] && row > 0) row--
        val stepX = if (dx > 0) 1 else -1
        // Rows go from the north: southwards is a row down
        val stepY = if (dy < 0) 1 else -1
        var t = t0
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
            val next = minOf(tx, ty, t1)
            if (next > t) out(row, column, t, next)
            if (next >= t1) return
            t = next
            if (tx <= ty) column += stepX
            if (ty <= tx) row += stepY
            if (column !in 0 until width || row !in 0 until height) return
        }
    }

    /** The length of the great circle from ([x0], [y0]) to ([x1], [y1]) (longitudes and latitudes) on the sphere (m). */
    private fun greatCircle(x0: Double, y0: Double, x1: Double, y1: Double): Double {
        val p0 = y0 * PI / 180
        val p1 = y1 * PI / 180
        val a = sin((p1 - p0) / 2).let { it * it } + cos(p0) * cos(p1) * sin((x1 - x0) * PI / 360).let { it * it }
        return 2 * EARTH_RADIUS * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /** Whether ([x], [y]) is inside the [rings] (even-odd: their holes are rings too). */
    private fun inside(rings: List<Ring>, x: Double, y: Double): Boolean {
        var inside = false
        for (ring in rings) {
            val xs = ring.xs
            val ys = ring.ys
            var j = xs.size - 1
            for (i in xs.indices) {
                if ((ys[i] > y) != (ys[j] > y) && x < (xs[j] - xs[i]) * (y - ys[i]) / (ys[j] - ys[i]) + xs[i]) inside = !inside
                j = i
            }
        }
        return inside
    }

    companion object {
        const val EARTH_RADIUS = 6_378_137.0
        private const val AXIS_X = 0
        private const val AXIS_Y = 1
    }

    /** A ring of vertices (not closed: its last vertex joins its first). */
    class Ring(var xs: DoubleArray, var ys: DoubleArray) {
        /** The signed area (shoelace): positive counterclockwise. */
        fun signedArea(): Double {
            var a = 0.0
            val n = xs.size
            for (i in 0 until n) {
                val j = (i + 1) % n
                a += xs[i] * ys[j] - xs[j] * ys[i]
            }
            return a / 2
        }

        fun reverse() {
            xs = xs.reversedArray()
            ys = ys.reversedArray()
        }

        /**
         * The ring clipped to the half plane where the coordinate [axis] (x or y) is at least [value] ([greater]) or at
         * most it (Sutherland-Hodgman, against a straight line: its area within the half plane kept, as signed), null
         * when nothing is left. A point on the line is exactly on it.
         */
        fun clip(axis: Int, value: Double, greater: Boolean): Ring? {
            val n = xs.size
            val ox = DoubleArray(2 * n)
            val oy = DoubleArray(2 * n)
            var m = 0
            fun kept(x: Double, y: Double): Boolean {
                val v = if (axis == AXIS_X) x else y
                return if (greater) v >= value else v <= value
            }
            var px = xs[n - 1]
            var py = ys[n - 1]
            var pIn = kept(px, py)
            for (i in 0 until n) {
                val cx = xs[i]
                val cy = ys[i]
                val cIn = kept(cx, cy)
                if (cIn != pIn) {
                    // Where the edge crosses the line, on it exactly
                    if (axis == AXIS_X) {
                        val t = (value - px) / (cx - px)
                        ox[m] = value; oy[m] = py + t * (cy - py)
                    } else {
                        val t = (value - py) / (cy - py)
                        ox[m] = px + t * (cx - px); oy[m] = value
                    }
                    m++
                }
                if (cIn) {
                    ox[m] = cx; oy[m] = cy; m++
                }
                px = cx; py = cy; pIn = cIn
            }
            return if (m < 3) null else Ring(ox.copyOf(m), oy.copyOf(m))
        }
    }
}
