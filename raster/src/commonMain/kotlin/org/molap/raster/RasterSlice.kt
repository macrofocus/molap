/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

/**
 * A slice of a [Raster]: [width] x [height] values (NaN where missing) row by row from the north, on its [grid] (that of
 * the raster, or of the level or every n-th cell of it read), and the range of the values.
 *
 * @author Luc Girardin
 */
class RasterSlice(
    val width: Int,
    val height: Int,
    val values: FloatArray,
    val grid: RasterGrid,
    val min: Double,
    val max: Double,
) {
    /** The west, south, east and north edges of the slice (degrees). */
    val bounds: DoubleArray get() = grid.bounds

    /** The value of the cell at the [row] and [column], from 0. */
    operator fun get(row: Int, column: Int): Float = values[row * width + column]

    /** The value of the cell nearest to [latitude], [longitude]; NaN outside the grid. */
    fun valueAt(latitude: Double, longitude: Double): Double =
        grid.cellAt(latitude, longitude)?.let { (row, column) -> get(row, column).toDouble() } ?: Double.NaN

    /** The row and column of the cell nearest to [latitude], [longitude], null outside the grid. */
    fun cellAt(latitude: Double, longitude: Double): Pair<Int, Int>? = grid.cellAt(latitude, longitude)
}
