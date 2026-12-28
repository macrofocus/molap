/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(kotlin.time.ExperimentalTime::class)

package org.molap.raster

import org.molap.array.ArraySlice
import org.molap.array.ArrayVariable
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * The slice on a grid of latitudes and longitudes covering it ([LonLatDrape]): what the maps drape, whose images are in
 * latitudes and longitudes, each cell the value of the cell of the slice holding its center, or, [smooth], linear
 * between the four around it. A slice on such a grid already is returned as it is.
 */
fun RasterSlice.toLonLat(maxCells: Int = 4_000_000, smooth: Boolean = false): RasterSlice =
    (grid as? RasterGrid.Projected)?.let { LonLatDrape(it, maxCells, smooth).drape(this) } ?: this

/**
 * A projected grid ([source]: a GeoTIFF in Swiss LV95, a UTM zone) draped over the maps, whose images are in latitudes
 * and longitudes: the grid of latitudes and longitudes covering it ([target], about as fine as it in its middle, of at
 * most about [maxCells] cells), the center of each of its cells placed in [source] exactly, once, so that the slices of
 * [source] (its times, its bands) are each taken onto it ([drape]) without placing them again. A cell takes the value of
 * the cell of the slice holding its center (as [Resampling.NEAREST]), or, [smooth], linear between the four around it
 * ([Resampling.BILINEAR]), and that of the cell holding it where there are not four (the outer half cells, next to a
 * cell without a value), so that the raster keeps its extent and its holes. NaN beyond half a cell outside.
 *
 * @author Luc Girardin
 */
class LonLatDrape(val source: RasterGrid.Projected, maxCells: Int = 4_000_000, val smooth: Boolean = false) {
    /** The grid of latitudes and longitudes that the slices are taken onto. */
    val target: RasterGrid.LonLat
    private val nearest: PointTaps
    private val linear: PointTaps?

    init {
        val (west, south, east, north) = source.bounds
        // The size of a cell of the grid in degrees, in its middle
        val width = source.width
        val height = source.height
        val p = DoubleArray(2)
        val q = DoubleArray(2)
        val r = (height / 2).coerceAtMost(maxOf(0, height - 2))
        val c = (width / 2).coerceAtMost(maxOf(0, width - 2))
        source.lonLat(r, c, p)
        val dLongitude = if (width > 1) abs(source.lonLat(r, c + 1, q)[0] - p[0]).takeIf { it > 0 } else null
        val dLatitude = if (height > 1) abs(source.lonLat(r + 1, c, q)[1] - p[1]).takeIf { it > 0 } else null
        var columns = maxOf(1, ceil((east - west) / (dLongitude ?: (east - west))).toInt())
        var rows = maxOf(1, ceil((north - south) / (dLatitude ?: (north - south))).toInt())
        if (columns.toLong() * rows > maxCells) {
            val f = sqrt(columns.toDouble() * rows / maxCells)
            columns = maxOf(1, (columns / f).toInt())
            rows = maxOf(1, (rows / f).toInt())
        }
        target = RasterGrid.LonLat(
            "latitude", "longitude",
            DoubleArray(rows) { north - (it + 0.5) * (north - south) / rows },
            DoubleArray(columns) { west + (it + 0.5) * (east - west) / columns },
        )
        val (atColumn, atRow) = positions(MESH)
        nearest = PointTaps(width, height, atColumn, atRow, Interpolation.NEAREST)
        linear = if (smooth) PointTaps(width, height, atColumn, atRow, Interpolation.BILINEAR) else null
    }

    /**
     * Where the center of each cell of the [target] lies in the [source] (its fractional column and row): exactly every
     * [step] cells and linearly in between, as GDAL's approximate transformer, then checked at the middle of each square of
     * that mesh; every cell placed exactly when one is a twentieth of a cell or more away.
     */
    private fun positions(step: Int): Pair<DoubleArray, DoubleArray> {
        val columns = target.width
        val rows = target.height
        val p = DoubleArray(2)
        fun exact(x: Int, y: Int, result: DoubleArray): DoubleArray {
            source.crs.fromWgs84(target.longitudes[x], target.latitudes[y], p)
            result[0] = fraction(source.xs, p[0])
            result[1] = fraction(source.ys, p[1])
            return result
        }
        val atColumn = DoubleArray(columns * rows)
        val atRow = DoubleArray(columns * rows)
        val e = DoubleArray(2)
        if (step <= 1 || columns <= step || rows <= step) {
            for (y in 0 until rows) for (x in 0 until columns) {
                exact(x, y, e)
                atColumn[y * columns + x] = e[0]
                atRow[y * columns + x] = e[1]
            }
            return atColumn to atRow
        }
        // The nodes of the mesh, the last row and column included
        val xs = ((0 until columns step step) + (columns - 1)).distinct()
        val ys = ((0 until rows step step) + (rows - 1)).distinct()
        val nodeColumn = Array(ys.size) { DoubleArray(xs.size) }
        val nodeRow = Array(ys.size) { DoubleArray(xs.size) }
        for ((j, y) in ys.withIndex()) for ((i, x) in xs.withIndex()) {
            exact(x, y, e)
            nodeColumn[j][i] = e[0]
            nodeRow[j][i] = e[1]
        }
        for (j in 0 until ys.size - 1) for (i in 0 until xs.size - 1) {
            val x0 = xs[i]; val x1 = xs[i + 1]; val y0 = ys[j]; val y1 = ys[j + 1]
            for (y in y0..y1) {
                val ty = (y - y0).toDouble() / (y1 - y0)
                for (x in x0..x1) {
                    val tx = (x - x0).toDouble() / (x1 - x0)
                    val k = y * columns + x
                    atColumn[k] = (nodeColumn[j][i] * (1 - tx) + nodeColumn[j][i + 1] * tx) * (1 - ty) + (nodeColumn[j + 1][i] * (1 - tx) + nodeColumn[j + 1][i + 1] * tx) * ty
                    atRow[k] = (nodeRow[j][i] * (1 - tx) + nodeRow[j][i + 1] * tx) * (1 - ty) + (nodeRow[j + 1][i] * (1 - tx) + nodeRow[j + 1][i + 1] * tx) * ty
                }
            }
            // The middle of the square, exactly: the mesh fine enough there
            val mx = (x0 + x1) / 2
            val my = (y0 + y1) / 2
            exact(mx, my, e)
            val k = my * columns + mx
            if (!(abs(e[0] - atColumn[k]) < TOLERANCE && abs(e[1] - atRow[k]) < TOLERANCE)) return positions(1)
        }
        return atColumn to atRow
    }

    private companion object {
        /** The cells between the nodes of the mesh of [positions]. */
        const val MESH = 8

        /** The most a position of the mesh may be away from the exact one (in cells of the source). */
        const val TOLERANCE = 0.05
    }

    /** [slice] (of the [source] grid) on the [target] grid, its minimum and maximum kept. */
    fun drape(slice: RasterSlice): RasterSlice {
        require(slice.width == source.width && slice.height == source.height) { "A slice of ${slice.width} x ${slice.height} on a grid of ${source.width} x ${source.height}" }
        val values = slice.values
        val width = slice.width
        val at = { r: Int, c: Int -> values[r * width + c].toDouble() }
        val out = FloatArray(target.width * target.height) { k ->
            if (!nearest.isPlaced(k)) Float.NaN
            else {
                val smoothed = linear?.takeIf { it.isPlaced(k) }?.value(k, at) ?: Double.NaN
                if (!smoothed.isNaN()) smoothed.toFloat() else nearest.value(k, at).toFloat()
            }
        }
        return RasterSlice(target.width, target.height, out, target, slice.min, slice.max)
    }
}

/**
 * How a raster's values are taken onto the cells of another grid ([resample]).
 *
 * @author Luc Girardin
 */
enum class Resampling {
    /** The value of the cell holding the center of the cell; NaN beyond half a cell outside the grid. */
    NEAREST,

    /**
     * Linear between the centers of the four cells around the center of the cell, as xarray's interp; NaN beyond the
     * outer centers or next to a cell without a value.
     */
    BILINEAR,

    /**
     * The mean of the cells the cell covers, each by the share of it covered and, on a grid of latitudes and longitudes,
     * by its area (as the mean of [zonal], exactextract's): to a coarser grid without aliasing.
     */
    AVERAGE,
}

/**
 * This raster on [grid], another grid (of latitudes and longitudes, or of projected coordinates in another system): its
 * values taken onto the cells of the grid by [resampling], computed as it is read, a window at a time (the cells of the
 * window placed in this raster, the window of this raster under them read and sampled). Its other dimensions are this
 * raster's; its variable [name] has the attributes of this raster's (units, long_name).
 *
 * Its arrays are laid out as those of [grid]: when [grid] is the grid of another raster (latitudes from the south, a
 * grid of 0..360 turned), a window of the result is the same window of that raster, so that [combine] takes both.
 */
suspend fun Raster.resample(grid: RasterGrid, resampling: Resampling = Resampling.BILINEAR, name: String = variable.name): Raster {
    // The coordinates of the target in the order of its arrays, else as its image is
    fun arrayOrder(image: DoubleArray, index: IntArray): DoubleArray {
        if (index.size != image.size || index.max() != image.size - 1) return image
        val out = DoubleArray(image.size)
        for (i in index.indices) out[index[i]] = image[i]
        return out
    }
    val (rows, columns, crs) = when (grid) {
        is RasterGrid.LonLat -> Triple(
            MemoryVariable(grid.latitude, listOf(grid.latitude), intArrayOf(grid.height), arrayOrder(grid.latitudes, grid.rowIndex), mapOf("units" to "degrees_north", "standard_name" to "latitude")),
            MemoryVariable(grid.longitude, listOf(grid.longitude), intArrayOf(grid.width), arrayOrder(grid.longitudes, grid.columnIndex), mapOf("units" to "degrees_east", "standard_name" to "longitude")),
            null,
        )
        is RasterGrid.Projected -> Triple(
            MemoryVariable(grid.y, listOf(grid.y), intArrayOf(grid.height), arrayOrder(grid.ys, grid.rowIndex), mapOf("standard_name" to "projection_y_coordinate", "axis" to "Y")),
            MemoryVariable(grid.x, listOf(grid.x), intArrayOf(grid.width), arrayOrder(grid.xs, grid.columnIndex), mapOf("standard_name" to "projection_x_coordinate", "axis" to "X")),
            grid.crs,
        )
    }
    val target = Raster.of(MemoryArrayDataset(name, listOf(rows, columns), crs), MemoryVariable("target", listOf(rows.name, columns.name), intArrayOf(grid.height, grid.width), DoubleArray(grid.height * grid.width)))
        ?: throw IllegalArgumentException("$grid is not a grid")
    val dimensions = others + listOf(rows.name, columns.name)
    val shape = IntArray(dimensions.size) { k -> if (k < others.size) size(others[k]) else if (k == others.size) grid.height else grid.width }
    val chunks = IntArray(dimensions.size) { k -> if (k < others.size) 1 else minOf(shape[k], 512) }
    val variable = ResampledVariable(name, dimensions, shape, chunks, this, target.grid, resampling)
    val otherCoordinates = others.mapNotNull { dataset.coordinates[it] }
    return Raster.of(MemoryArrayDataset(name, listOf(rows, columns) + otherCoordinates + variable, crs), variable)
        ?: throw IllegalStateException("$name is not on a grid")
}

/** The variable of [resample]: the window of the target read is placed in the [source] and sampled there. */
private class ResampledVariable(
    override val name: String,
    override val dimensions: List<String>,
    override val shape: IntArray,
    override val chunkShape: IntArray,
    private val source: Raster,
    /** The target grid, as the arrays of the result are laid out ([RasterGrid.rowIndex], [RasterGrid.columnIndex]). */
    private val target: RasterGrid,
    private val resampling: Resampling,
) : ArrayVariable {
    override fun attribute(name: String): String? = source.variable.attribute(name)
    override val isTime: Boolean get() = false
    override val isString: Boolean get() = false

    /** The row of the image of the target of each row of its arrays (and the same of the columns). */
    private val imageRow = IntArray(target.height).also { a -> for (i in target.rowIndex.indices) a[target.rowIndex[i]] = i }
    private val imageColumn = IntArray(target.width).also { a -> for (i in target.columnIndex.indices) a[target.columnIndex[i]] = i }

    override suspend fun read(selection: List<ArraySlice>?): DoubleArray {
        val s = selection ?: shape.map { ArraySlice.all(it) }
        val others = source.others
        val rowSlice = s[others.size]
        val columnSlice = s[others.size + 1]
        val nRows = rowSlice.count
        val nColumns = columnSlice.count
        val cells = nRows * nColumns
        val combinations = (0 until others.size).fold(1) { n, k -> n * s[k].count }
        val out = DoubleArray(combinations * cells) { Double.NaN }
        if (cells == 0 || combinations == 0) return out
        val geometry = GridGeometry(source.grid)
        val targetGeometry = GridGeometry(target)
        // The cells of the window in longitudes and latitudes: their centers, or for an average their outlines
        val p = DoubleArray(2)
        fun lonLat(x: Double, y: Double): DoubleArray {
            when (target) {
                is RasterGrid.LonLat -> { p[0] = x; p[1] = y }
                is RasterGrid.Projected -> target.crs.toWgs84(x, y, p)
            }
            return p
        }
        var taps: PointTaps? = null
        var coverages: Array<Coverage?>? = null
        var rowFrom = Int.MAX_VALUE
        var rowTo = Int.MIN_VALUE
        var columnFrom = Int.MAX_VALUE
        var columnTo = Int.MIN_VALUE
        if (resampling == Resampling.AVERAGE) {
            val factory = org.macrofocus.kts.geom.GeometryFactory()
            coverages = Array(cells) { k ->
                val r = imageRow[rowSlice[k / nColumns]]
                val c = imageColumn[columnSlice[k % nColumns]]
                val corners = listOf(c to r, c + 1 to r, c + 1 to r + 1, c to r + 1).map { (i, j) ->
                    lonLat(targetGeometry.xEdges[i], targetGeometry.yEdges[j]).let { org.macrofocus.kts.geom.Coordinate(it[0], it[1]) }
                }
                geometry.coverage(factory.createPolygon((corners + corners.first()).toTypedArray())).takeIf { it.size > 0 }?.also { coverage ->
                    rowFrom = minOf(rowFrom, coverage.rows.min()); rowTo = maxOf(rowTo, coverage.rows.max())
                    columnFrom = minOf(columnFrom, coverage.columns.min()); columnTo = maxOf(columnTo, coverage.columns.max())
                }
            }
        } else {
            val longitudes = DoubleArray(cells)
            val latitudes = DoubleArray(cells)
            for (k in 0 until cells) {
                val r = imageRow[rowSlice[k / nColumns]]
                val c = imageColumn[columnSlice[k % nColumns]]
                lonLat(targetGeometry.xCenters[c], targetGeometry.yCenters[r])
                longitudes[k] = p[0]
                latitudes[k] = p[1]
            }
            val t = PointTaps(geometry, longitudes, latitudes, if (resampling == Resampling.NEAREST) Interpolation.NEAREST else Interpolation.BILINEAR)
            taps = t
            for (k in 0 until cells) if (t.isPlaced(k)) {
                rowFrom = minOf(rowFrom, t.rows(k).first); rowTo = maxOf(rowTo, t.rows(k).last)
                columnFrom = minOf(columnFrom, t.columns(k).first); columnTo = maxOf(columnTo, t.columns(k).last)
            }
        }
        // Nothing of the source under the window
        if (rowFrom > rowTo) return out
        val width = columnTo - columnFrom + 1
        val index = IntArray(others.size)
        for (combination in 0 until combinations) {
            // The indices of the other dimensions of this combination, the last fastest
            var rest = combination
            for (k in others.indices.reversed()) {
                index[k] = rest % s[k].count
                rest /= s[k].count
            }
            val indices = others.indices.associate { k -> others[k] to s[k][index[k]] }
            val values = source.window(indices, rowFrom..rowTo, columnFrom..columnTo)
            val at = { r: Int, c: Int -> values[(r - rowFrom) * width + c - columnFrom] }
            val offset = combination * cells
            if (taps != null) {
                for (k in 0 until cells) if (taps.isPlaced(k)) out[offset + k] = taps.value(k, at)
            } else {
                for (k in 0 until cells) {
                    val coverage = coverages!![k] ?: continue
                    var weights = 0.0
                    var weighted = 0.0
                    for (i in 0 until coverage.size) {
                        val v = at(coverage.rows[i], coverage.columns[i])
                        if (v.isNaN()) continue
                        val w = coverage.fractions[i] * coverage.areas[i]
                        weights += w
                        weighted += v * w
                    }
                    if (weights > 0) out[offset + k] = weighted / weights
                }
            }
        }
        return out
    }

    override suspend fun readTimes(selection: List<ArraySlice>?): Array<kotlin.time.Instant?> = throw IllegalStateException("$name is not a time")

    override suspend fun readStrings(selection: List<ArraySlice>?): Array<String?> = throw IllegalStateException("$name is not a text")
}
