/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import org.molap.array.ArrayDataset
import org.molap.array.ArraySlice
import org.molap.array.ArrayVariable
import org.molap.array.cStrides
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.round
import kotlin.math.sqrt

/**
 * A numerical [variable] of an [ArrayDataset] on a horizontal [grid], read slice by slice: the grid at given indices of
 * its [others] dimensions (a time, a level, a band), oriented as an image ([slice]): the rows from north to south, the
 * columns from west to east.
 *
 * The grids found ([of]): of latitudes and longitudes ([RasterGrid.LonLat]: the dimensions whose coordinates have the
 * standard_name latitude and longitude, or units in degrees north and east, or the names lat/latitude and
 * lon/longitude; longitudes from 0 to 360 brought to -180 to 180), or of projected coordinates in the coordinate system
 * of the dataset ([RasterGrid.Projected]: the coordinates projection_x_coordinate and projection_y_coordinate, or of
 * the axes X and Y, in [ArrayDataset.crs]). Its [levels] are the coarser copies of the dataset that have the variable
 * (the overviews of a GeoTIFF), read instead when they are fine enough ([sliceWithin]).
 *
 * Latitudes and longitudes stored as floats of 32 bits (as those of HYDE 3.5: 179.95819 for 179.958333) are snapped
 * to the grid they stand for ([of]'s `snap`), so that the edges of its cells are the multiples of its step they are.
 *
 * @author Luc Girardin
 */
class Raster private constructor(
    val dataset: ArrayDataset,
    val variable: ArrayVariable,
    val grid: RasterGrid,
    /** The coarser copies of this raster, finest first. */
    val levels: List<Raster> = emptyList(),
) {
    /** The other dimensions of the variable (time, level, band...), in its order. */
    val others: List<String> = variable.dimensions.filter { it != grid.rowDimension && it != grid.columnDimension }

    /** The size of a [dimension] of the dataset, which must have it. */
    fun size(dimension: String): Int = dataset.dimensions.getValue(dimension)

    /** The columns of a slice read whole. */
    val width: Int get() = grid.width

    /** The rows of a slice read whole. */
    val height: Int get() = grid.height

    /** The west, south, east and north edges of the grid (degrees). */
    val bounds: DoubleArray get() = grid.bounds

    /** Whether the grid goes all around the earth (the edges of its image then meet). */
    val isGlobal: Boolean get() = grid.isGlobal

    /**
     * The grid at [indices] of the [others] (their first index when missing), every [stride]-th row and column: the
     * values decoded (missing ones NaN), row by row from the north.
     */
    suspend fun slice(indices: Map<String, Int> = emptyMap(), stride: Int = 1): RasterSlice {
        val g = grid
        val dims = variable.dimensions
        val rowK = dims.indexOf(g.rowDimension)
        val columnK = dims.indexOf(g.columnDimension)
        val selection = dims.map { d ->
            when (d) {
                g.rowDimension, g.columnDimension -> ArraySlice.all(size(d))
                else -> ArraySlice.index((indices[d] ?: 0).coerceIn(0, size(d) - 1))
            }
        }
        val values = variable.read(selection)
        val nRows = size(g.rowDimension)
        val nColumns = size(g.columnDimension)
        // Where the element (row, column) is among the values read: the other dimensions have one index each
        val rowStride = if (rowK < columnK) nColumns else 1
        val columnStride = if (rowK < columnK) 1 else nRows
        val rows = (g.height + stride - 1) / stride
        val columns = (g.width + stride - 1) / stride
        val out = FloatArray(rows * columns)
        var min = Double.POSITIVE_INFINITY
        var max = Double.NEGATIVE_INFINITY
        for (r in 0 until rows) {
            val row = g.rowIndex[r * stride]
            for (c in 0 until columns) {
                val v = values[row * rowStride + g.columnIndex[c * stride] * columnStride]
                out[r * columns + c] = v.toFloat()
                if (!v.isNaN()) {
                    if (v < min) min = v
                    if (v > max) max = v
                }
            }
        }
        return RasterSlice(columns, rows, out, g.strided(stride), if (min <= max) min else Double.NaN, if (min <= max) max else Double.NaN)
    }

    /**
     * The values of the cells of the [rows] and [columns] of the grid (row-major: from the north, from the west) at
     * [indices] of the [others], as decoded (doubles: the statistics keep the precision of the raster): only the part of
     * the array holding them read.
     */
    suspend fun window(indices: Map<String, Int>, rows: IntRange, columns: IntRange): DoubleArray {
        val g = grid
        if (rows.isEmpty() || columns.isEmpty()) return DoubleArray(0)
        // Held in memory: copied from where the values are, row by row (in parallel when large)
        direct(indices)?.let { cells ->
            val width = columns.count()
            val out = DoubleArray(rows.count() * width)
            inParallel(rows.count(), maxOf(1, 65_536 / width)) { from, to ->
                for (i in from until to) {
                    val r = rows.first + i
                    if (cells.rowsContiguous) {
                        val start = cells.rowStart(r) + columns.first
                        cells.values.copyInto(out, i * width, start, start + width)
                    } else {
                        inBlocks(0, width) { a, b -> for (c in a until b) out[i * width + c] = cells[r, columns.first + c] }
                    }
                }
            }
            return out
        }
        val dims = variable.dimensions
        val rowK = dims.indexOf(g.rowDimension)
        val columnK = dims.indexOf(g.columnDimension)
        val rowFrom = rows.minOf { g.rowIndex[it] }
        val rowTo = rows.maxOf { g.rowIndex[it] }
        val columnFrom = columns.minOf { g.columnIndex[it] }
        val columnTo = columns.maxOf { g.columnIndex[it] }
        val selection = dims.map { d ->
            when (d) {
                g.rowDimension -> ArraySlice(rowFrom, rowTo + 1)
                g.columnDimension -> ArraySlice(columnFrom, columnTo + 1)
                else -> ArraySlice.index((indices[d] ?: 0).coerceIn(0, size(d) - 1))
            }
        }
        val values = variable.read(selection)
        val nRows = rowTo - rowFrom + 1
        val nColumns = columnTo - columnFrom + 1
        // Read in the order of the image (rows from the north in the order of the array, columns likewise): as it is
        if (rowK < columnK && rows.count() == nRows && columns.count() == nColumns &&
            rows.all { g.rowIndex[it] - rowFrom == it - rows.first } && columns.all { g.columnIndex[it] - columnFrom == it - columns.first }
        ) return values
        val rowStride = if (rowK < columnK) nColumns else 1
        val columnStride = if (rowK < columnK) 1 else nRows
        val out = DoubleArray(rows.count() * columns.count())
        var k = 0
        for (r in rows) {
            val row = (g.rowIndex[r] - rowFrom) * rowStride
            for (c in columns) out[k++] = values[row + (g.columnIndex[c] - columnFrom) * columnStride]
        }
        return out
    }

    /**
     * The values of the cells of the [rows] and [columns] of the grid at the indices [steps] of [dimension] (one of the
     * [others]), the others at [indices]: step by step, each step row-major as [window] gives it, read at once (a chunk
     * holding several steps decoded once).
     */
    suspend fun windowOver(dimension: String, steps: IntRange, indices: Map<String, Int>, rows: IntRange, columns: IntRange): DoubleArray {
        require(dimension in others) { "$dimension is not a dimension of ${variable.name} beside its grid ($others)" }
        val g = grid
        if (steps.isEmpty() || rows.isEmpty() || columns.isEmpty()) return DoubleArray(0)
        require(steps.first >= 0 && steps.last < size(dimension)) { "Steps $steps of $dimension (${size(dimension)})" }
        val dims = variable.dimensions
        val rowFrom = rows.minOf { g.rowIndex[it] }
        val rowTo = rows.maxOf { g.rowIndex[it] }
        val columnFrom = columns.minOf { g.columnIndex[it] }
        val columnTo = columns.maxOf { g.columnIndex[it] }
        val selection = dims.map { d ->
            when (d) {
                g.rowDimension -> ArraySlice(rowFrom, rowTo + 1)
                g.columnDimension -> ArraySlice(columnFrom, columnTo + 1)
                dimension -> ArraySlice(steps.first, steps.last + 1)
                else -> ArraySlice.index((indices[d] ?: 0).coerceIn(0, size(d) - 1))
            }
        }
        val values = variable.read(selection)
        val strides = cStrides(IntArray(dims.size) { selection[it].count })
        val rowStride = strides[dims.indexOf(g.rowDimension)]
        val columnStride = strides[dims.indexOf(g.columnDimension)]
        val stepStride = strides[dims.indexOf(dimension)]
        val out = DoubleArray(steps.count() * rows.count() * columns.count())
        var k = 0
        for (s in steps) {
            val step = (s - steps.first) * stepStride
            for (r in rows) {
                val row = step + (g.rowIndex[r] - rowFrom) * rowStride
                for (c in columns) out[k++] = values[row + (g.columnIndex[c] - columnFrom) * columnStride]
            }
        }
        return out
    }

    /**
     * The slice at [indices] of at most about [maxCells] cells: of the finest of this raster and its [levels] that has no
     * more, else the coarsest of them in blocks of cells averaged ([aggregate]), as datashader rather than every n-th
     * cell, which aliases (a checkerboard read every other cell is of one color).
     */
    suspend fun sliceWithin(indices: Map<String, Int> = emptyMap(), maxCells: Int = 4_000_000): RasterSlice {
        val candidates = listOf(this) + levels
        val fitting = candidates.firstOrNull { it.width.toLong() * it.height <= maxCells }
        if (fitting != null) return fitting.slice(indices)
        val coarsest = candidates.minBy { it.width.toLong() * it.height }
        val factor = maxOf(1, ceil(sqrt(coarsest.width.toDouble() * coarsest.height / maxCells)).toInt())
        return coarsest.aggregate(indices, factor)
    }

    /**
     * The grid at [indices] of the [others] in blocks of [factor] × [factor] cells from its north-west corner (as the
     * grid is: rows from the north, columns from the west), each the [statistic] of the values of its cells: the
     * [ZonalStatistic.MEAN], [ZonalStatistic.SUM], [ZonalStatistic.MIN], [ZonalStatistic.MAX] or the
     * [ZonalStatistic.COUNT] of the cells with a value (the cells without left out; NaN without any, 0 for the sum and
     * the count). The blocks of the south and east edges have the cells there are, their coordinates the mean of
     * theirs: as xarray's `coarsen(…, boundary="pad")` on the grid in that order.
     *
     * Read by windows of whole blocks about the size of the chunks of the variable (its tiles, its strips), so that each
     * chunk is decoded about once and a raster larger than the memory can be (at most about 8 million values at once).
     */
    suspend fun aggregate(indices: Map<String, Int> = emptyMap(), factor: Int, statistic: ZonalStatistic = ZonalStatistic.MEAN): RasterSlice =
        aggregateWindow(indices, factor, statistic, 0, 0, grid.height, grid.width, grid)

    /**
     * The part of the grid of its [rows] and [columns] (of its image) in blocks of [factor] × [factor] cells from its
     * north-west corner, as [aggregate] does for the whole grid.
     */
    suspend fun aggregate(indices: Map<String, Int>, factor: Int, statistic: ZonalStatistic, rows: IntRange, columns: IntRange): RasterSlice {
        require(factor >= 1) { "Factor $factor" }
        require(!rows.isEmpty() && !columns.isEmpty() && rows.first >= 0 && columns.first >= 0 && rows.last < grid.height && columns.last < grid.width) { "Rows $rows and columns $columns of ${grid.height} x ${grid.width}" }
        return aggregateWindow(indices, factor, statistic, rows.first, columns.first, rows.count(), columns.count(), grid.window(rows, columns))
    }

    /**
     * The part of the grid under the box of longitudes and latitudes from [west] to [east] and [south] to [north] at
     * [indices] of the [others], of at most about [maxCells] cells: of the finest of this raster and its [levels] whose
     * cells there are no more, else of the coarsest of them in blocks of cells averaged ([aggregate]); null when the
     * grid is not under the box. What a map shows of a raster as it is zoomed in, at about the resolution of the screen.
     */
    suspend fun sliceIn(indices: Map<String, Int>, west: Double, south: Double, east: Double, north: Double, maxCells: Int = 4_000_000): RasterSlice? {
        val candidates = listOf(this) + levels
        for (candidate in candidates) {
            val (rows, columns) = candidate.grid.cellsIn(west, south, east, north) ?: return null
            if (rows.count().toLong() * columns.count() <= maxCells) {
                val values = candidate.window(indices, rows, columns)
                val out = FloatArray(values.size) { values[it].toFloat() }
                var min = Double.POSITIVE_INFINITY
                var max = Double.NEGATIVE_INFINITY
                for (v in values) if (!v.isNaN()) { if (v < min) min = v; if (v > max) max = v }
                return RasterSlice(columns.count(), rows.count(), out, candidate.grid.window(rows, columns), if (min <= max) min else Double.NaN, if (min <= max) max else Double.NaN)
            }
        }
        val coarsest = candidates.minBy { it.width.toLong() * it.height }
        val (rows, columns) = coarsest.grid.cellsIn(west, south, east, north) ?: return null
        val factor = maxOf(1, ceil(sqrt(rows.count().toDouble() * columns.count() / maxCells)).toInt())
        return coarsest.aggregate(indices, factor, ZonalStatistic.MEAN, rows, columns)
    }

    /**
     * The cells of the rows from [rowOrigin] and the columns from [columnOrigin] ([height] × [width] of them, of the image
     * of the grid) in blocks of [factor] × [factor], the blocks from that origin; the grid of the result that of [part]
     * aggregated.
     */
    private suspend fun aggregateWindow(indices: Map<String, Int>, factor: Int, statistic: ZonalStatistic, rowOrigin: Int, columnOrigin: Int, height: Int, width: Int, part: RasterGrid): RasterSlice {
        require(factor >= 1) { "Factor $factor" }
        require(statistic in AGGREGATIONS) { "$statistic is not an aggregation of cells (${AGGREGATIONS.joinToString()})" }
        val columns = (width + factor - 1) / factor
        val rows = (height + factor - 1) / factor
        val out = FloatArray(rows * columns)
        // Held in memory: the rows of blocks in parallel, from where the values are
        direct(indices)?.let { cells ->
            val ranges = inParallel(rows, maxOf(1, 65_536 / (factor * width))) { from, to ->
                val range = doubleArrayOf(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
                val sums = DoubleArray(columns)
                val counts = IntArray(columns)
                val lows = DoubleArray(columns)
                val highs = DoubleArray(columns)
                for (blockRow in from until to) {
                    sums.fill(0.0); counts.fill(0); lows.fill(Double.POSITIVE_INFINITY); highs.fill(Double.NEGATIVE_INFINITY)
                    for (r in rowOrigin + blockRow * factor until rowOrigin + minOf(height, (blockRow + 1) * factor)) {
                        if (cells.rowsContiguous) {
                            val start = cells.rowStart(r) + columnOrigin
                            val values = cells.values
                            inBlocks(0, columns, 128) { first, last ->
                                for (b in first until last) {
                                    var sum = 0.0
                                    var count = 0
                                    var low = lows[b]
                                    var high = highs[b]
                                    for (i in start + b * factor until start + minOf(width, (b + 1) * factor)) {
                                        val v = values[i]
                                        if (v.isNaN()) continue
                                        sum += v
                                        count++
                                        if (v < low) low = v
                                        if (v > high) high = v
                                    }
                                    sums[b] += sum
                                    counts[b] += count
                                    lows[b] = low
                                    highs[b] = high
                                }
                            }
                        } else {
                            for (c in 0 until width) {
                                val v = cells[r, columnOrigin + c]
                                if (v.isNaN()) continue
                                val b = c / factor
                                sums[b] += v
                                counts[b]++
                                if (v < lows[b]) lows[b] = v
                                if (v > highs[b]) highs[b] = v
                            }
                        }
                    }
                    inBlocks(0, columns, 128) { first, last ->
                        var low = range[0]
                        var high = range[1]
                        for (b in first until last) {
                            val count = counts[b]
                            val value = when (statistic) {
                                ZonalStatistic.SUM -> sums[b]
                                ZonalStatistic.COUNT -> count.toDouble()
                                ZonalStatistic.MIN -> if (count > 0) lows[b] else Double.NaN
                                ZonalStatistic.MAX -> if (count > 0) highs[b] else Double.NaN
                                else -> if (count > 0) sums[b] / count else Double.NaN
                            }
                            out[blockRow * columns + b] = value.toFloat()
                            if (!value.isNaN()) {
                                if (value < low) low = value
                                if (value > high) high = value
                            }
                        }
                        range[0] = low
                        range[1] = high
                    }
                }
                range
            }
            val min = ranges.minOf { it[0] }
            val max = ranges.maxOf { it[1] }
            return RasterSlice(columns, rows, out, part.aggregated(factor), if (min <= max) min else Double.NaN, if (min <= max) max else Double.NaN)
        }
        // Windows of whole blocks, at least a chunk high and wide, of at most about overValues values
        val dims = variable.dimensions
        fun blocksOf(chunk: Int) = maxOf(1, (chunk + factor - 1) / factor)
        val bandRows = factor * blocksOf(variable.chunkShape[dims.indexOf(grid.rowDimension)])
        val windowColumns = factor * maxOf(1, minOf(blocksOf(variable.chunkShape[dims.indexOf(grid.columnDimension)]), (overValues / bandRows / factor).toInt()))
        var min = Double.POSITIVE_INFINITY
        var max = Double.NEGATIVE_INFINITY
        for (rowFrom in 0 until height step bandRows) {
            val rowTo = minOf(height, rowFrom + bandRows)
            for (columnFrom in 0 until width step windowColumns) {
                val columnTo = minOf(width, columnFrom + windowColumns)
                val values = window(indices, rowOrigin + rowFrom until rowOrigin + rowTo, columnOrigin + columnFrom until columnOrigin + columnTo)
                val w = columnTo - columnFrom
                for (blockRow in rowFrom / factor until (rowTo + factor - 1) / factor) {
                    for (blockColumn in columnFrom / factor until (columnTo + factor - 1) / factor) {
                        var sum = 0.0
                        var count = 0
                        var low = Double.POSITIVE_INFINITY
                        var high = Double.NEGATIVE_INFINITY
                        for (r in blockRow * factor until minOf(rowTo, (blockRow + 1) * factor)) {
                            val row = (r - rowFrom) * w - columnFrom
                            for (c in blockColumn * factor until minOf(columnTo, (blockColumn + 1) * factor)) {
                                val v = values[row + c]
                                if (v.isNaN()) continue
                                sum += v
                                count++
                                if (v < low) low = v
                                if (v > high) high = v
                            }
                        }
                        val value = when (statistic) {
                            ZonalStatistic.SUM -> sum
                            ZonalStatistic.COUNT -> count.toDouble()
                            ZonalStatistic.MIN -> if (count > 0) low else Double.NaN
                            ZonalStatistic.MAX -> if (count > 0) high else Double.NaN
                            else -> if (count > 0) sum / count else Double.NaN
                        }
                        out[blockRow * columns + blockColumn] = value.toFloat()
                        if (!value.isNaN()) {
                            if (value < min) min = value
                            if (value > max) max = value
                        }
                    }
                }
            }
        }
        return RasterSlice(columns, rows, out, part.aggregated(factor), if (min <= max) min else Double.NaN, if (min <= max) max else Double.NaN)
    }

    override fun toString(): String = "Raster(${variable.name}: $grid, others $others, ${levels.size} levels)"

    companion object {
        /** The statistics [aggregate] takes of the cells of a block. */
        val AGGREGATIONS: Set<ZonalStatistic> = setOf(ZonalStatistic.MEAN, ZonalStatistic.SUM, ZonalStatistic.MIN, ZonalStatistic.MAX, ZonalStatistic.COUNT)

        /** Whether the sorted [longitudes] have no gap wider than twice their median spacing. */
        private fun contiguous(longitudes: DoubleArray): Boolean {
            if (longitudes.size < 3) return true
            val sorted = longitudes.sorted()
            val gaps = sorted.zipWithNext { a, b -> b - a }.filter { it > 1e-9 }
            if (gaps.isEmpty()) return true
            val median = gaps.sorted()[gaps.size / 2]
            return gaps.max() <= 2 * median
        }

        private fun latitudeOf(dataset: ArrayDataset, variable: ArrayVariable) =
            variable.dimensions.firstOrNull { d -> dataset.coordinates[d]?.isLatitude == true }

        private fun longitudeOf(dataset: ArrayDataset, variable: ArrayVariable) =
            variable.dimensions.firstOrNull { d -> dataset.coordinates[d]?.isLongitude == true }

        private fun xOf(dataset: ArrayDataset, variable: ArrayVariable) =
            variable.dimensions.firstOrNull { d -> dataset.coordinates[d]?.isProjectionX == true }

        private fun yOf(dataset: ArrayDataset, variable: ArrayVariable) =
            variable.dimensions.firstOrNull { d -> dataset.coordinates[d]?.isProjectionY == true }

        /** Whether [variable] of [dataset] is on a grid: of latitudes and longitudes, or projected in a known coordinate system. */
        private fun onGrid(dataset: ArrayDataset, variable: ArrayVariable): Boolean =
            variable.isNumeric && (
                (latitudeOf(dataset, variable) != null && longitudeOf(dataset, variable) != null) ||
                    (dataset.crs?.isSupported == true && xOf(dataset, variable) != null && yOf(dataset, variable) != null)
                )

        /** The variables of [dataset] on a grid: numerical, along a latitude and a longitude, or projected coordinates. */
        fun variables(dataset: ArrayDataset): List<ArrayVariable> = dataset.dataVariables.filter { onGrid(dataset, it) }

        /** The raster of [variable] of [dataset], its coordinates snapped (`of(dataset, variable, snap = true)`). */
        suspend fun of(dataset: ArrayDataset, variable: ArrayVariable): Raster? = of(dataset, variable, snap = true)

        /**
         * The raster of [variable] of [dataset] (and of its levels), its coordinates read; null when it is not on a grid.
         * With [snap], latitudes and longitudes stored as floats of 32 bits that are evenly spaced by 1/k of a degree
         * are taken for the centers of that grid ([snapped]), computed in doubles; as they are otherwise.
         */
        suspend fun of(dataset: ArrayDataset, variable: ArrayVariable, snap: Boolean): Raster? {
            val grid = gridOf(dataset, variable, snap) ?: return null
            val levels = dataset.levels.mapNotNull { level -> level[variable.name]?.let { v -> gridOf(level, v, snap)?.let { Raster(level, v, it) } } }
            return Raster(dataset, variable, grid, levels)
        }

        private suspend fun gridOf(dataset: ArrayDataset, variable: ArrayVariable, snap: Boolean): RasterGrid? {
            if (!onGrid(dataset, variable)) return null
            val latitude = latitudeOf(dataset, variable)
            val longitude = longitudeOf(dataset, variable)
            if (latitude != null && longitude != null) return lonLat(dataset, latitude, longitude, snap)
            return projected(dataset, xOf(dataset, variable)!!, yOf(dataset, variable)!!)
        }

        /**
         * The centers of the regular grid that the [coordinates] (degrees) stand for when they are stored as floats of
         * 32 bits (each of them a float, as read from one), spaced by 1/k of a degree (k a whole number, the step within
         * 1e-4 of it, relatively) and each within a tenth of a step of where that grid puts it (written by a program
         * adding the step in floats, they drift by a few hundredths of a step over thousands of cells): the first center
         * at the nearest multiple of half the step (an odd one when the edges are multiples of the step, as HYDE's), the
         * others computed from it in doubles. Null otherwise (coordinates in doubles, uneven, of another step): kept as
         * they are.
         */
        internal fun snapped(coordinates: DoubleArray): DoubleArray? {
            val n = coordinates.size
            if (n < 2 || coordinates.any { it.isNaN() || it.toFloat().toDouble() != it }) return null
            val step = (coordinates[n - 1] - coordinates[0]) / (n - 1)
            val k = round(1 / abs(step))
            if (k < 1 || abs(1 / k - abs(step)) > 1e-4 / k) return null
            val direction = if (step > 0) 1 else -1
            // In halves of the step: the first center, then two halves per cell
            val first = round(coordinates[0] * 2 * k)
            val snapped = DoubleArray(n) { (first + 2.0 * direction * it) / (2 * k) }
            val tolerance = 0.1 / k
            for (i in 0 until n) if (abs(coordinates[i] - snapped[i]) > tolerance) return null
            return snapped
        }

        private suspend fun lonLat(dataset: ArrayDataset, latitude: String, longitude: String, snap: Boolean): RasterGrid.LonLat {
            val storedLats = dataset.coordinates.getValue(latitude).read()
            val storedLons = dataset.coordinates.getValue(longitude).read()
            val lats = (if (snap) snapped(storedLats) else null) ?: storedLats
            val rawLons = (if (snap) snapped(storedLons) else null) ?: storedLons
            // Longitudes from 0 to 360 brought to [-180, 180), unless that splits the grid in two (a region across
            // the antimeridian, 120 to 240, then kept as it is); a region across the antimeridian in longitudes of
            // -180 to 180 (170 to 180, then -180 to -170), split in two as they are, taken to 0..360 (170 to 190)
            val shifted = when {
                rawLons.all { it in 0.0..360.0 } && rawLons.any { it > 180.0 } ->
                    DoubleArray(rawLons.size) { if (rawLons[it] >= 180.0) rawLons[it] - 360.0 else rawLons[it] }.takeIf { contiguous(it) } ?: rawLons
                rawLons.all { it in -180.0..180.0 } && rawLons.any { it < 0.0 } && !contiguous(rawLons) ->
                    DoubleArray(rawLons.size) { if (rawLons[it] < 0.0) rawLons[it] + 360.0 else rawLons[it] }.takeIf { contiguous(it) } ?: rawLons
                else -> rawLons
            }
            val columnIndex = shifted.indices.sortedBy { shifted[it] }.toIntArray()
            val rowIndex = lats.indices.sortedByDescending { lats[it] }.toIntArray()
            // A longitude repeated (0 and 360) kept once
            val columns = columnIndex.filterIndexed { i, k -> i == 0 || abs(shifted[k] - shifted[columnIndex[i - 1]]) > 1e-9 }.toIntArray()
            return RasterGrid.LonLat(
                latitude, longitude,
                DoubleArray(rowIndex.size) { lats[rowIndex[it]] }, DoubleArray(columns.size) { shifted[columns[it]] },
                rowIndex, columns,
            )
        }

        private suspend fun projected(dataset: ArrayDataset, x: String, y: String): RasterGrid.Projected {
            val xs = dataset.coordinates.getValue(x).read()
            val ys = dataset.coordinates.getValue(y).read()
            // Columns from the west, rows from the north, whatever the order of the arrays
            val columnIndex = xs.indices.sortedBy { xs[it] }.toIntArray()
            val rowIndex = ys.indices.sortedByDescending { ys[it] }.toIntArray()
            return RasterGrid.Projected(
                x, y,
                DoubleArray(columnIndex.size) { xs[columnIndex[it]] }, DoubleArray(rowIndex.size) { ys[rowIndex[it]] },
                dataset.crs!!, rowIndex, columnIndex,
            )
        }
    }
}
