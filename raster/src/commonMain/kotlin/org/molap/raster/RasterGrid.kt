/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import org.molap.geometry.CoordinateSystem
import kotlin.math.abs

/**
 * Where the cells of a [Raster] are on the earth: the two dimensions of its rows and columns, their positions, and the
 * cell at a longitude and latitude. Rows go from the north (the top), columns from the west (the left). Two kinds so
 * far: a grid of latitudes and longitudes ([LonLat]), and a grid of projected coordinates in a coordinate system
 * ([Projected]: a GeoTIFF in Swiss LV95, a UTM zone); curvilinear grids are not supported yet.
 *
 * @author Luc Girardin
 */
sealed class RasterGrid {
    /** The dimension along the rows of an image of the grid (from the north). */
    abstract val rowDimension: String

    /** The dimension along its columns (from the west). */
    abstract val columnDimension: String

    /** The columns of the grid. */
    abstract val width: Int

    /** The rows of the grid. */
    abstract val height: Int

    /** The west, south, east and north edges of the grid (degrees): half a cell beyond its outer centers. */
    abstract val bounds: DoubleArray

    /** Whether the grid goes all around the earth (the edges of its image then meet). */
    val isGlobal: Boolean get() = bounds[2] - bounds[0] >= 359.0

    /** For each row, its index along [rowDimension]; for each column, its index along [columnDimension]. */
    internal abstract val rowIndex: IntArray
    internal abstract val columnIndex: IntArray

    /** The row and column of the cell nearest to [latitude], [longitude], null outside the grid. */
    abstract fun cellAt(latitude: Double, longitude: Double): Pair<Int, Int>?

    /** The longitude and latitude (degrees) of the center of the cell at [row], [column], in [result]. */
    abstract fun lonLat(row: Int, column: Int, result: DoubleArray = DoubleArray(2)): DoubleArray

    /** The grid of every [stride]-th row and column, as a slice read so has it. */
    internal abstract fun strided(stride: Int): RasterGrid

    /**
     * The grid of the blocks of [factor] × [factor] cells from its north-west corner ([Raster.aggregate]): the
     * coordinate of a block the mean of those of its cells (fewer in the blocks of the south and east edges).
     */
    internal abstract fun aggregated(factor: Int): RasterGrid

    /** The part of the grid of its [rows] and [columns] (of its image: from the north, from the west). */
    internal abstract fun window(rows: IntRange, columns: IntRange): RasterGrid

    /**
     * The rows and columns of the cells of the grid under the box of longitudes and latitudes from [west] to [east] and
     * [south] to [north] (degrees; for a projected grid, the box taken into its coordinates along its edges), null when
     * none is under it.
     */
    fun cellsIn(west: Double, south: Double, east: Double, north: Double): Pair<IntRange, IntRange>? {
        val geometry = GridGeometry(this)
        var minX = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        when (this) {
            is LonLat -> {
                // A box beside a grid of 0..360 degrees moved by a turn onto it
                val shift = if (east < geometry.xEdges.first()) 360.0 else if (west > geometry.xEdges.last()) -360.0 else 0.0
                minX = west + shift; maxX = east + shift; minY = south; maxY = north
            }
            is Projected -> {
                val p = DoubleArray(2)
                for (k in 0..16) {
                    val t = k / 16.0
                    for ((lon, lat) in listOf(west + t * (east - west) to south, west + t * (east - west) to north, west to south + t * (north - south), east to south + t * (north - south))) {
                        crs.fromWgs84(lon, lat, p)
                        if (p[0].isNaN() || p[1].isNaN()) continue
                        minX = minOf(minX, p[0]); maxX = maxOf(maxX, p[0]); minY = minOf(minY, p[1]); maxY = maxOf(maxY, p[1])
                    }
                }
            }
        }
        if (!(minX < maxX && minY < maxY)) return null
        if (maxX <= geometry.xEdges.first() || minX >= geometry.xEdges.last() || maxY <= geometry.yEdges.last() || minY >= geometry.yEdges.first()) return null
        val firstRow = geometry.rowOf(maxY)
        val firstColumn = geometry.columnOf(minX)
        // Not the cells that only touch the box: those beyond its east and south edges, on an edge of cells
        var lastRow = geometry.rowOf(minY)
        var lastColumn = geometry.columnOf(maxX)
        if (lastRow > firstRow && geometry.yEdges[lastRow] <= minY) lastRow--
        if (lastColumn > firstColumn && geometry.xEdges[lastColumn] >= maxX) lastColumn--
        return firstRow..lastRow to firstColumn..lastColumn
    }

    /** The regular grids made by code ([lonLat], [projected]: the cells to [rasterize] rows into). */
    companion object

    /**
     * A grid of 1-D latitudes and longitudes (regular or nearly so): the dimensions [latitude] and [longitude], the
     * [latitudes] of its rows from north to south, the [longitudes] of its columns from west to east, in [-180, 180)
     * (as they are when they are not within 0..360, or when a region across the antimeridian would be split).
     */
    class LonLat internal constructor(
        val latitude: String,
        val longitude: String,
        val latitudes: DoubleArray,
        val longitudes: DoubleArray,
        override val rowIndex: IntArray = IntArray(latitudes.size) { it },
        override val columnIndex: IntArray = IntArray(longitudes.size) { it },
    ) : RasterGrid() {
        override val rowDimension: String get() = latitude
        override val columnDimension: String get() = longitude
        override val width: Int get() = longitudes.size
        override val height: Int get() = latitudes.size

        override val bounds: DoubleArray = run {
            val dx = if (longitudes.size > 1) (longitudes.last() - longitudes.first()) / (longitudes.size - 1) else 1.0
            val dy = if (latitudes.size > 1) (latitudes.first() - latitudes.last()) / (latitudes.size - 1) else 1.0
            doubleArrayOf(
                longitudes.first() - dx / 2, maxOf(-90.0, latitudes.last() - dy / 2),
                longitudes.last() + dx / 2, minOf(90.0, latitudes.first() + dy / 2),
            )
        }

        override fun cellAt(latitude: Double, longitude: Double): Pair<Int, Int>? {
            val lon = if (longitude < bounds[0]) longitude + 360.0 else if (longitude > bounds[2]) longitude - 360.0 else longitude
            if (latitude < bounds[1] || latitude > bounds[3] || lon < bounds[0] || lon > bounds[2]) return null
            return nearest(latitudes, latitude) to nearest(longitudes, lon)
        }

        override fun lonLat(row: Int, column: Int, result: DoubleArray): DoubleArray {
            result[0] = longitudes[column]
            result[1] = latitudes[row]
            return result
        }

        override fun strided(stride: Int): RasterGrid = if (stride <= 1) this else LonLat(
            latitude, longitude,
            DoubleArray((latitudes.size + stride - 1) / stride) { latitudes[it * stride] },
            DoubleArray((longitudes.size + stride - 1) / stride) { longitudes[it * stride] },
        )

        override fun aggregated(factor: Int): RasterGrid = if (factor <= 1) this else LonLat(latitude, longitude, blockMeans(latitudes, factor), blockMeans(longitudes, factor))

        override fun window(rows: IntRange, columns: IntRange): RasterGrid = LonLat(
            latitude, longitude, latitudes.sliceArray(rows), longitudes.sliceArray(columns), rowIndex.sliceArray(rows), columnIndex.sliceArray(columns),
        )

        override fun toString(): String = "LonLat(${latitudes.size} x ${longitudes.size})"
    }

    /**
     * A grid of 1-D projected coordinates in [crs] (meters of Swiss LV95, of a UTM zone): the dimensions [x] and [y],
     * the [xs] of its columns from west to east (ascending), the [ys] of its rows from north to south (descending).
     */
    class Projected internal constructor(
        val x: String,
        val y: String,
        val xs: DoubleArray,
        val ys: DoubleArray,
        val crs: CoordinateSystem,
        override val rowIndex: IntArray = IntArray(ys.size) { it },
        override val columnIndex: IntArray = IntArray(xs.size) { it },
    ) : RasterGrid() {
        override val rowDimension: String get() = y
        override val columnDimension: String get() = x
        override val width: Int get() = xs.size
        override val height: Int get() = ys.size

        /** The edges of the grid in its coordinates: half a cell beyond its outer centers (west, south, east, north). */
        val extent: DoubleArray = run {
            val dx = if (xs.size > 1) (xs.last() - xs.first()) / (xs.size - 1) else 1.0
            val dy = if (ys.size > 1) (ys.first() - ys.last()) / (ys.size - 1) else 1.0
            doubleArrayOf(xs.first() - dx / 2, ys.last() - dy / 2, xs.last() + dx / 2, ys.first() + dy / 2)
        }

        /** The longitudes and latitudes of its outline, 64 points along each edge (a projection bends the edges). */
        override val bounds: DoubleArray = run {
            var west = Double.POSITIVE_INFINITY
            var south = Double.POSITIVE_INFINITY
            var east = Double.NEGATIVE_INFINITY
            var north = Double.NEGATIVE_INFINITY
            val p = DoubleArray(2)
            val (x0, y0, x1, y1) = extent
            for (k in 0..64) {
                val t = k / 64.0
                for ((x, y) in listOf(x0 + t * (x1 - x0) to y0, x0 + t * (x1 - x0) to y1, x0 to y0 + t * (y1 - y0), x1 to y0 + t * (y1 - y0))) {
                    crs.toWgs84(x, y, p)
                    west = minOf(west, p[0]); east = maxOf(east, p[0])
                    south = minOf(south, p[1]); north = maxOf(north, p[1])
                }
            }
            doubleArrayOf(west, maxOf(-90.0, south), east, minOf(90.0, north))
        }

        override fun cellAt(latitude: Double, longitude: Double): Pair<Int, Int>? {
            val p = crs.fromWgs84(longitude, latitude)
            if (p[0] < extent[0] || p[0] > extent[2] || p[1] < extent[1] || p[1] > extent[3]) return null
            return nearest(ys, p[1]) to nearest(xs, p[0])
        }

        override fun lonLat(row: Int, column: Int, result: DoubleArray): DoubleArray = crs.toWgs84(xs[column], ys[row], result)

        override fun strided(stride: Int): RasterGrid = if (stride <= 1) this else Projected(
            x, y,
            DoubleArray((xs.size + stride - 1) / stride) { xs[it * stride] },
            DoubleArray((ys.size + stride - 1) / stride) { ys[it * stride] },
            crs,
        )

        override fun aggregated(factor: Int): RasterGrid = if (factor <= 1) this else Projected(x, y, blockMeans(xs, factor), blockMeans(ys, factor), crs)

        override fun window(rows: IntRange, columns: IntRange): RasterGrid = Projected(
            x, y, xs.sliceArray(columns), ys.sliceArray(rows), crs, rowIndex.sliceArray(rows), columnIndex.sliceArray(columns),
        )

        override fun toString(): String = "Projected(${ys.size} x ${xs.size} in ${crs.name})"
    }
}

/** The means of [values] by blocks of [factor] from the first, the last block of those left. */
internal fun blockMeans(values: DoubleArray, factor: Int): DoubleArray = DoubleArray((values.size + factor - 1) / factor) { k ->
    val from = k * factor
    val to = minOf(values.size, from + factor)
    var sum = 0.0
    for (i in from until to) sum += values[i]
    sum / (to - from)
}

/** The index of the value of the sorted (ascending or descending) [axis] nearest to [value]. */
internal fun nearest(axis: DoubleArray, value: Double): Int {
    var best = 0
    var distance = Double.POSITIVE_INFINITY
    // A binary search, then the closer neighbour
    var lo = 0
    var hi = axis.size - 1
    val ascending = axis.size < 2 || axis[1] >= axis[0]
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val d = abs(axis[mid] - value)
        if (d < distance) {
            distance = d
            best = mid
        }
        if ((axis[mid] < value) == ascending) lo = mid + 1 else hi = mid - 1
    }
    return best
}

/**
 * The step between the values of [axis] when they are equally spaced (within a billionth of the step), else NaN: then
 * [fraction] is `(value - axis[0]) / step`, without a search.
 */
internal fun regularStep(axis: DoubleArray): Double {
    if (axis.size < 2) return Double.NaN
    val step = (axis[axis.size - 1] - axis[0]) / (axis.size - 1)
    if (step == 0.0) return Double.NaN
    for (i in 1 until axis.size) if (abs(axis[i] - axis[i - 1] - step) > 1e-9 * abs(step)) return Double.NaN
    return step
}

/**
 * The fractional index of [value] along the sorted (ascending or descending) [axis]: an index where it equals a value
 * of the axis, linear in between, extrapolated beyond its ends by their spacing.
 */
internal fun fraction(axis: DoubleArray, value: Double): Double {
    val n = axis.size
    if (n == 1) return 0.0
    val ascending = axis[1] >= axis[0]
    // The segment holding the value: the last index whose value is not beyond it
    var lo = 0
    var hi = n - 2
    while (lo < hi) {
        val mid = (lo + hi + 1) ushr 1
        if ((axis[mid] <= value) == ascending) lo = mid else hi = mid - 1
    }
    val a = axis[lo]
    val b = axis[lo + 1]
    return if (b == a) lo.toDouble() else lo + (value - a) / (b - a)
}
