/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import org.molap.geometry.CoordinateSystem
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * How a value is taken at a point of a raster ([valuesAt]).
 *
 * @author Luc Girardin
 */
enum class Interpolation {
    /** The value of the cell holding the point. */
    NEAREST,

    /**
     * Linear between the centers of the four cells around the point, as xarray's interp; NaN beyond the outer centers
     * or next to a cell without a value.
     */
    BILINEAR,
}

/**
 * The values of this raster at [indices] of its other dimensions at the points of [longitudes] and [latitudes] (of
 * WGS84), by [interpolation]; NaN outside the grid (half a cell beyond its outer centers) or where there is no value.
 * The values are read once whole when the raster has at most 8 million cells, else around each point.
 *
 * @param crs the coordinate system of the points, as [zonal] takes it: null for longitudes and latitudes of WGS84; the
 * [RasterGrid.Projected.crs] of a projected grid (that object) for points in the coordinates of the grid ([longitudes]
 * the x, [latitudes] the y), taken as they are; any other system, transformed
 */
suspend fun Raster.valuesAt(
    longitudes: DoubleArray,
    latitudes: DoubleArray,
    indices: Map<String, Int> = emptyMap(),
    interpolation: Interpolation = Interpolation.NEAREST,
    crs: CoordinateSystem? = null,
): DoubleArray {
    val taps = PointTaps(GridGeometry(grid, crs), longitudes, latitudes, interpolation)
    // Held in memory: the values read where they are, in parallel
    direct(indices)?.let { direct ->
        val out = DoubleArray(longitudes.size)
        inParallel(out.size, 16_384) { from, to ->
            inBlocks(from, to) { a, b -> for (i in a until b) out[i] = if (!taps.isPlaced(i)) Double.NaN else taps.value(i, direct) }
        }
        return out
    }
    val cells = RasterCells(this, indices)
    return DoubleArray(longitudes.size) { i ->
        if (!taps.isPlaced(i)) Double.NaN else taps.value(i, cells.window(taps.rows(i), taps.columns(i)))
    }
}

/**
 * The values of this raster at the points of [longitudes] and [latitudes] at each of the [steps] of [dimension] (one of
 * its [Raster.others], a time), the other dimensions at [indices]: per step (from the first of [steps]), a value per
 * point, as [valuesAt] gives them for one step (the points in [crs] as there). The cells around the points are found
 * once, and read for many steps at once ([readOver]).
 */
suspend fun Raster.valuesAtOver(
    dimension: String,
    longitudes: DoubleArray,
    latitudes: DoubleArray,
    indices: Map<String, Int> = emptyMap(),
    interpolation: Interpolation = Interpolation.NEAREST,
    steps: IntRange = 0 until size(dimension),
    crs: CoordinateSystem? = null,
): Array<DoubleArray> {
    val taps = PointTaps(GridGeometry(grid, crs), longitudes, latitudes, interpolation)
    val out = Array(steps.count()) { DoubleArray(longitudes.size) { Double.NaN } }
    val placed = (0 until taps.size).filter { taps.isPlaced(it) }
    readOver(dimension, steps, indices, placed.map { taps.rows(it) to taps.columns(it) }) { step, k, at ->
        out[step][placed[k]] = taps.value(placed[k], at)
    }
    return out
}

/**
 * The cells around each point of [longitudes] and [latitudes] that [interpolation] takes its value from (the cell holding
 * it, or the four around it and where it lies between them), none for a point outside the grid.
 *
 * @author Luc Girardin
 */
internal class PointTaps private constructor(val size: Int, private val interpolation: Interpolation) {
    private val r0 = IntArray(size) { -1 }
    private val c0 = IntArray(size)

    // The second row and column and the weights: only bilinear (nearest takes one cell, at r0, c0)
    private val bilinear = interpolation == Interpolation.BILINEAR
    private val r1 = IntArray(if (bilinear) size else 0)
    private val c1 = IntArray(if (bilinear) size else 0)
    private val fx = DoubleArray(if (bilinear) size else 0)
    private val fy = DoubleArray(if (bilinear) size else 0)

    constructor(geometry: GridGeometry, longitudes: DoubleArray, latitudes: DoubleArray, interpolation: Interpolation) : this(longitudes.size, interpolation) {
        require(longitudes.size == latitudes.size) { "${longitudes.size} longitudes, ${latitudes.size} latitudes" }
        val width = geometry.grid.width
        val height = geometry.grid.height
        if (geometry.asIs && !geometry.xStep.isNaN() && !geometry.yStep.isNaN()) {
            // In the coordinates of a grid of equal steps: a division per axis, no call (cheap before it is compiled too)
            val west = geometry.xEdges[0]
            val east = geometry.xEdges[width]
            val north = geometry.yEdges[0]
            val south = geometry.yEdges[height]
            val x0 = geometry.xCenters[0]
            val y0 = geometry.yCenters[0]
            val xStep = geometry.xStep
            val yStep = geometry.yStep
            inParallel(size, 16_384) { from, to ->
                inBlocks(from, to) { a, b -> for (i in a until b) {
                    val x = longitudes[i]
                    val y = latitudes[i]
                    // Not NaN, on the grid
                    if (!(x >= west && x <= east && y <= north && y >= south)) continue
                    val column = (x - x0) / xStep
                    val row = (y - y0) / yStep
                    if (bilinear) place(i, column, row, width, height) else {
                        r0[i] = row.roundToInt().coerceIn(0, height - 1)
                        c0[i] = column.roundToInt().coerceIn(0, width - 1)
                    }
                } }
            }
            return
        }
        // In parallel: each point placed on its own
        inParallel(size, 16_384) { from, to ->
            val p = DoubleArray(2)
            inBlocks(from, to) { a, b -> for (i in a until b) {
                val position = position(geometry, longitudes[i], latitudes[i], p) ?: continue
                place(i, position[0], position[1], geometry.grid.width, geometry.grid.height)
            } }
        }
    }

    /**
     * The taps of the points at the fractional [columns] and [rows] of a grid of [width] x [height] cells (an index at the
     * center of a cell; NaN, or beyond half a cell outside, for a point outside it).
     */
    constructor(width: Int, height: Int, columns: DoubleArray, rows: DoubleArray, interpolation: Interpolation) : this(columns.size, interpolation) {
        for (i in 0 until size) {
            val column = columns[i]
            val row = rows[i]
            if (column.isNaN() || row.isNaN() || column < -0.5 || row < -0.5 || column > width - 0.5 || row > height - 0.5) continue
            place(i, column, row, width, height)
        }
    }

    private fun place(i: Int, column: Double, row: Double, width: Int, height: Int) {
            when (interpolation) {
                Interpolation.NEAREST -> {
                    r0[i] = row.roundToInt().coerceIn(0, height - 1)
                    c0[i] = column.roundToInt().coerceIn(0, width - 1)
                }
                Interpolation.BILINEAR -> {
                    if (column < 0 || row < 0 || column > width - 1 || row > height - 1) return
                    c0[i] = floor(column).toInt().coerceAtMost(maxOf(0, width - 2))
                    r0[i] = floor(row).toInt().coerceAtMost(maxOf(0, height - 2))
                    c1[i] = minOf(c0[i] + 1, width - 1)
                    r1[i] = minOf(r0[i] + 1, height - 1)
                    fx[i] = column - c0[i]
                    fy[i] = row - r0[i]
                }
            }
    }

    /** Whether point [i] lies on the grid. */
    fun isPlaced(i: Int): Boolean = r0[i] >= 0

    fun rows(i: Int): IntRange = r0[i]..(if (bilinear) r1[i] else r0[i])

    fun columns(i: Int): IntRange = c0[i]..(if (bilinear) c1[i] else c0[i])

    /** The value at point [i], from the [cells] of a raster held in memory. */
    fun value(i: Int, cells: DirectCells): Double = when (interpolation) {
        Interpolation.NEAREST -> cells[r0[i], c0[i]]
        Interpolation.BILINEAR -> {
            val a = cells[r0[i], c0[i]]
            val b = cells[r0[i], c1[i]]
            val c = cells[r1[i], c0[i]]
            val d = cells[r1[i], c1[i]]
            (a * (1 - fx[i]) + b * fx[i]) * (1 - fy[i]) + (c * (1 - fx[i]) + d * fx[i]) * fy[i]
        }
    }

    /** The value at point [i], from the values of the cells [at] (row, column). */
    fun value(i: Int, at: (Int, Int) -> Double): Double = when (interpolation) {
        Interpolation.NEAREST -> at(r0[i], c0[i])
        Interpolation.BILINEAR -> {
            val a = at(r0[i], c0[i])
            val b = at(r0[i], c1[i])
            val c = at(r1[i], c0[i])
            val d = at(r1[i], c1[i])
            (a * (1 - fx[i]) + b * fx[i]) * (1 - fy[i]) + (c * (1 - fx[i]) + d * fx[i]) * fy[i]
        }
    }
}

/**
 * The fractional column and row of the point (an index at the center of a cell, linear in between), in [result]; null
 * outside the grid (half a cell beyond its outer centers).
 */
private fun position(geometry: GridGeometry, longitude: Double, latitude: Double, result: DoubleArray): DoubleArray? {
    // In the coordinates of the grid (from the system of the points), then on a grid of 0..360 degrees a turn east or west
    geometry.toGrid(longitude, latitude, 0.0, result)
    var x = result[0]
    val y = result[1]
    if (geometry.grid is RasterGrid.LonLat && geometry.lonLat) {
        if (x < geometry.xEdges.first()) x += 360.0 else if (x > geometry.xEdges.last()) x -= 360.0
    }
    // Not NaN (a point without coordinates), on the grid
    if (!(x >= geometry.xEdges.first() && x <= geometry.xEdges.last() && y <= geometry.yEdges.first() && y >= geometry.yEdges.last())) return null
    result[0] = geometry.columnFraction(x)
    result[1] = geometry.rowFraction(y)
    return result
}
