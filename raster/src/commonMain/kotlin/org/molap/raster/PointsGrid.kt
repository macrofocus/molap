/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The grid of latitudes and longitudes whose cells points are the centers of, and the cell of each point ([cells]:
 * row-major from the north and the west, -1 for a point without one): the rows of a raster read as data (a row per
 * cell, or per cell and time, their latitude and longitude those of the cell), shown as cells rather than as discs.
 * Found from the points themselves ([of]), so that the rows of a raster saved as a table (a CSV,
 * a document) are found on their grid as those read from the raster.
 *
 * @author Luc Girardin
 */
class PointsGrid(val grid: RasterGrid.LonLat, val cells: IntArray) {
    /** The latitudes of the cells (degrees): of the step of the rows. */
    val latitudeStep: Double get() = if (grid.height > 1) (grid.latitudes.first() - grid.latitudes.last()) / (grid.height - 1) else 0.0

    /** The longitudes of the cells (degrees): of the step of the columns. */
    val longitudeStep: Double get() = if (grid.width > 1) (grid.longitudes.last() - grid.longitudes.first()) / (grid.width - 1) else 0.0

    companion object {
        /** The steps of an axis within this share of each other are those of one grid (a Gaussian grid is not regular). */
        private const val TOLERANCE = 0.02

        /** The share of the cells taken with a neighbour taken too, at least. */
        private const val TOGETHER = 0.9

        /**
         * The grid of the points of [longitudes] and [latitudes] (NaN for a point without a place), null when they are not
         * on one: when the distinct latitudes and longitudes are not apart by about the same step (or by whole multiples
         * of it, the values between then on the grid too: a grid of the land only), when a point is not on a center,
         * when the grid would have more than [maxCells] cells, when the points take fewer than [minShare] of its cells,
         * or when the cells they take are scattered (fewer than 9 in 10 beside another taken: the stations of a network
         * rounded to a tenth of a degree are not a grid). The longitudes of 0..360 are brought to -180..180.
         */
        fun of(longitudes: DoubleArray, latitudes: DoubleArray, maxCells: Int = 4_000_000, minShare: Double = 0.2): PointsGrid? {
            require(longitudes.size == latitudes.size) { "${longitudes.size} longitudes, ${latitudes.size} latitudes" }
            val n = longitudes.size
            val lons = DoubleArray(n) { i -> longitudes[i].let { if (it >= 180.0 && it <= 360.0) it - 360.0 else it } }
            val placed = (0 until n).filter { !lons[it].isNaN() && !latitudes[it].isNaN() }
            if (placed.size < 4) return null
            val xs = axis(DoubleArray(placed.size) { lons[placed[it]] }) ?: return null
            val ys = axis(DoubleArray(placed.size) { latitudes[placed[it]] }) ?: return null
            if (xs.size < 2 || ys.size < 2 || xs.size.toLong() * ys.size > maxCells) return null
            val columns = xs.size
            // From the north
            val rowsFromNorth = ys.reversedArray()
            val cells = IntArray(n) { -1 }
            val xStep = (xs.last() - xs.first()) / (xs.size - 1)
            val yStep = (ys.last() - ys.first()) / (ys.size - 1)
            val used = BooleanArray(xs.size * ys.size)
            var distinct = 0
            for (i in placed) {
                val c = nearest(xs, lons[i])
                val r = nearest(rowsFromNorth, latitudes[i])
                // On a center, not between
                if (abs(xs[c] - lons[i]) > TOLERANCE * xStep || abs(rowsFromNorth[r] - latitudes[i]) > TOLERANCE * yStep) return null
                val cell = r * columns + c
                cells[i] = cell
                if (!used[cell]) {
                    used[cell] = true
                    distinct++
                }
            }
            if (distinct < minShare * used.size) return null
            // Cells together, as those of a raster (its land, its region), not scattered over a lattice as stations are
            val rows = ys.size
            var together = 0
            for (cell in used.indices) {
                if (!used[cell]) continue
                val r = cell / columns
                val c = cell % columns
                if ((c > 0 && used[cell - 1]) || (c < columns - 1 && used[cell + 1]) || (r > 0 && used[cell - columns]) || (r < rows - 1 && used[cell + columns])) together++
            }
            if (together < TOGETHER * distinct) return null
            return PointsGrid(RasterGrid.LonLat("lat", "lon", rowsFromNorth, xs), cells)
        }

        /**
         * The values of an axis of a grid from [values]: their distinct values when they are apart by about the same
         * step (the median of their steps), the values every step from the first to the last when they are apart by
         * whole multiples of it (gaps), null otherwise (a step shorter than it).
         */
        private fun axis(values: DoubleArray): DoubleArray? {
            values.sort()
            val range = values.last() - values.first()
            if (range <= 0) return null
            // The distinct values, those within a billionth of the range one
            val distinct = ArrayList<Double>()
            for (v in values) if (distinct.isEmpty() || v - distinct.last() > 1e-9 * range) distinct += v
            if (distinct.size < 2) return null
            val steps = DoubleArray(distinct.size - 1) { distinct[it + 1] - distinct[it] }
            // The usual step, the median: a value between two others (a point off the grid) is a step shorter than it
            val usual = steps.sortedArray()[steps.size / 2]
            if (steps.all { abs(it - usual) <= TOLERANCE * usual }) return distinct.toDoubleArray()
            // Whole multiples of the step: a grid with gaps, filled
            for (s in steps) {
                val k = (s / usual).roundToInt()
                if (k < 1 || abs(s - k * usual) > TOLERANCE * usual * k) return null
            }
            val count = (range / usual).roundToInt() + 1
            return DoubleArray(count) { values.first() + it * range / (count - 1) }
        }
    }
}
