/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The [statistics] of all the cells of this raster at [indices] of its other dimensions: as [zonal] gives them for a
 * polygon covering the whole grid (the count of the cells with a value, their area, sum, minimum and maximum; their mean
 * and standard deviation weighted by the area of the cells on a grid of latitudes and longitudes, plain on a projected
 * one), without listing the cells (terra's `global`, PostGIS's `ST_SummaryStats`). Without a cell with a value, the
 * count, the area and the sum are 0, the others NaN.
 *
 * The rows are read by bands of about 8 million cells (all at once when the raster is held in memory) and computed in
 * parallel; the standard deviation takes a second pass, around the mean.
 */
suspend fun Raster.statistics(
    statistics: Collection<ZonalStatistic> = ZonalStatistic.entries,
    indices: Map<String, Int> = emptyMap(),
): Map<ZonalStatistic, Double> {
    val geometry = GridGeometry(grid)
    val width = grid.width
    val height = grid.height
    // The area of a cell: the width of its column by the height of its row (on the sphere, by the band of latitudes)
    val columnWidths = DoubleArray(width) { geometry.xEdges[it + 1] - geometry.xEdges[it] }
    val geographic = grid is RasterGrid.LonLat
    val rowHeights = DoubleArray(height) { r ->
        val top = geometry.yEdges[r]
        val bottom = geometry.yEdges[r + 1]
        if (geographic) GridGeometry.EARTH_RADIUS * GridGeometry.EARTH_RADIUS * PI / 180 * abs(sin(top * PI / 180) - sin(bottom * PI / 180)) else top - bottom
    }
    val uniform = columnWidths.all { it == columnWidths[0] }
    val cells = direct(indices)

    /** [work] of the rows of each band, its values (row-major, rows from [top]) in parallel; the results of every band. */
    suspend fun <R> overRows(work: (values: DoubleArray, start: (Int) -> Int, contiguous: Boolean, from: Int, to: Int, at: (Int, Int) -> Double) -> R): List<R> {
        val results = ArrayList<R>()
        if (cells != null) {
            results += inParallel(height, maxOf(1, 65_536 / width)) { from, to ->
                work(cells.values, cells::rowStart, cells.rowsContiguous, from, to, cells::get)
            }
            return results
        }
        val band = maxOf(1, (RasterCells.WHOLE / width).toInt())
        for (top in 0 until height step band) {
            val bottom = minOf(height, top + band)
            val values = window(indices, top until bottom, 0 until width)
            results += inParallel(bottom - top, maxOf(1, 65_536 / width)) { from, to ->
                work(values, { r -> (r - top) * width }, true, top + from, top + to) { r, c -> values[(r - top) * width + c] }
            }
        }
        return results
    }

    /** The sums, weights and bounds of a part of the cells, to be combined with those of the other parts. */
    class Partial(var count: Double = 0.0, var sum: Double = 0.0, var weights: Double = 0.0, var weighted: Double = 0.0,
                  var min: Double = Double.POSITIVE_INFINITY, var max: Double = Double.NEGATIVE_INFINITY)

    /** The sums of a row of cells, from one block of them to the next; the lowest and highest those of [partial]. */
    class Row(private val partial: Partial) {
        var count = 0
        var sum = 0.0
        var weighted = 0.0
        var widths = 0.0

        fun start() { count = 0; sum = 0.0; weighted = 0.0; widths = 0.0 }

        fun add(count: Int, sum: Double, weighted: Double, widths: Double, min: Double, max: Double) {
            this.count += count
            this.sum = sum
            this.weighted = weighted
            this.widths = widths
            partial.min = min
            partial.max = max
        }
    }

    val partials = overRows { values, start, contiguous, from, to, at ->
        val p = Partial()
        val row = Row(p)
        for (r in from until to) {
            row.start()
            if (contiguous) {
                val s = start(r)
                inBlocks(0, width) { a, b ->
                    var count = 0
                    var sum = row.sum
                    var weighted = row.weighted
                    var widths = row.widths
                    var min = p.min
                    var max = p.max
                    for (c in a until b) {
                        val v = values[s + c]
                        if (v.isNaN()) continue
                        count++
                        sum += v
                        if (!uniform) { weighted += v * columnWidths[c]; widths += columnWidths[c] }
                        if (v < min) min = v
                        if (v > max) max = v
                    }
                    row.add(count, sum, weighted, widths, min, max)
                }
            } else {
                inBlocks(0, width) { a, b ->
                    var count = 0
                    var sum = row.sum
                    var weighted = row.weighted
                    var widths = row.widths
                    var min = p.min
                    var max = p.max
                    for (c in a until b) {
                        val v = at(r, c)
                        if (v.isNaN()) continue
                        count++
                        sum += v
                        if (!uniform) { weighted += v * columnWidths[c]; widths += columnWidths[c] }
                        if (v < min) min = v
                        if (v > max) max = v
                    }
                    row.add(count, sum, weighted, widths, min, max)
                }
            }
            if (uniform) { row.weighted = row.sum * columnWidths[0]; row.widths = row.count * columnWidths[0] }
            p.count += row.count
            p.sum += row.sum
            p.weights += row.widths * rowHeights[r]
            p.weighted += row.weighted * rowHeights[r]
        }
        p
    }
    val total = Partial()
    for (p in partials) {
        total.count += p.count; total.sum += p.sum; total.weights += p.weights; total.weighted += p.weighted
        if (p.min < total.min) total.min = p.min
        if (p.max > total.max) total.max = p.max
    }
    val mean = if (total.weights > 0) total.weighted / total.weights else Double.NaN
    val stdev = if (ZonalStatistic.STDEV !in statistics || total.weights <= 0) Double.NaN else {
        val squares = overRows { values, start, contiguous, from, to, at ->
            var all = 0.0
            val squares = DoubleArray(1)
            for (r in from until to) {
                squares[0] = 0.0
                if (contiguous && uniform) {
                    val s = start(r)
                    inBlocks(0, width) { a, b ->
                        var row = squares[0]
                        for (i in s + a until s + b) {
                            val v = values[i]
                            if (v.isNaN()) continue
                            val d = v - mean
                            row += d * d
                        }
                        squares[0] = row
                    }
                    squares[0] *= columnWidths[0]
                } else {
                    inBlocks(0, width) { a, b ->
                        var row = squares[0]
                        for (c in a until b) {
                            val v = at(r, c)
                            if (v.isNaN()) continue
                            val d = v - mean
                            row += d * d * columnWidths[c]
                        }
                        squares[0] = row
                    }
                }
                all += squares[0] * rowHeights[r]
            }
            all
        }.sum()
        sqrt(squares / total.weights)
    }
    val found = total.min <= total.max
    return statistics.associateWith { statistic ->
        when (statistic) {
            ZonalStatistic.COUNT -> total.count
            ZonalStatistic.AREA -> total.weights
            ZonalStatistic.SUM -> total.sum
            ZonalStatistic.MEAN -> mean
            ZonalStatistic.MIN -> if (found) total.min else Double.NaN
            ZonalStatistic.MAX -> if (found) total.max else Double.NaN
            ZonalStatistic.STDEV -> stdev
        }
    }
}
