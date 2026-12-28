/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.raster

import org.molap.array.ArrayDataset
import org.molap.array.ArraySlice
import org.molap.array.ArrayVariable
import org.molap.array.cStrides
import org.molap.geometry.CoordinateSystem
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Rasters without a file: the results of operations ([rasterize]) held in memory, as datasets of
 * their own, so that they are read as any raster (sliced, aggregated, their values at points and within polygons, over
 * a map).
 *
 * @author Luc Girardin
 */
object MemoryRaster {
    /**
     * The raster of [values] (row-major, from the north and the west, NaN for a cell without a value) on [grid], a
     * variable [name] with [attributes] (units, long_name...): a dataset of its own, its coordinates those of the grid
     * as it is shown (latitudes from the north, longitudes from the west within -180..180; the y from the north and x
     * from the west of a projected grid, in its coordinate system).
     */
    suspend fun of(grid: RasterGrid, values: DoubleArray, name: String, attributes: Map<String, String> = emptyMap()): Raster {
        require(values.size == grid.width * grid.height) { "${values.size} values for a grid of ${grid.width} x ${grid.height}" }
        val (rows, columns, crs) = when (grid) {
            is RasterGrid.LonLat -> Triple(
                MemoryVariable(grid.latitude, listOf(grid.latitude), intArrayOf(grid.height), grid.latitudes, mapOf("units" to "degrees_north", "standard_name" to "latitude")),
                MemoryVariable(grid.longitude, listOf(grid.longitude), intArrayOf(grid.width), grid.longitudes, mapOf("units" to "degrees_east", "standard_name" to "longitude")),
                null,
            )
            is RasterGrid.Projected -> Triple(
                MemoryVariable(grid.y, listOf(grid.y), intArrayOf(grid.height), grid.ys, mapOf("standard_name" to "projection_y_coordinate", "axis" to "Y")),
                MemoryVariable(grid.x, listOf(grid.x), intArrayOf(grid.width), grid.xs, mapOf("standard_name" to "projection_x_coordinate", "axis" to "X")),
                grid.crs,
            )
        }
        val variable = MemoryVariable(name, listOf(grid.rowDimension, grid.columnDimension), intArrayOf(grid.height, grid.width), values, attributes)
        val dataset = MemoryArrayDataset(name, listOf(rows, columns, variable), crs)
        return Raster.of(dataset, variable) ?: throw IllegalStateException("$name is not on a grid")
    }
}

/**
 * A dataset whose [variables] are in memory ([MemoryVariable]) or computed when read: its dimensions those of its
 * variables, its coordinates the variables of one dimension named after it.
 *
 * @author Luc Girardin
 */
class MemoryArrayDataset(
    override val title: String?,
    override val variables: List<ArrayVariable>,
    override val crs: CoordinateSystem? = null,
) : ArrayDataset {
    override val dimensions: Map<String, Int> = LinkedHashMap<String, Int>().apply {
        for (v in variables) for ((k, d) in v.dimensions.withIndex()) {
            val size = v.shape[k]
            val known = put(d, size)
            require(known == null || known == size) { "Dimension $d of ${v.name}: $size, elsewhere $known" }
        }
    }

    override val coordinates: Map<String, ArrayVariable> =
        variables.filter { it.dimensions.size == 1 && it.dimensions[0] == it.name }.associateBy { it.name }

    override val auxiliaryCoordinates: List<ArrayVariable> get() = emptyList()
}

/**
 * A variable of numbers in memory: [values] in C order over [dimensions] of [shape].
 *
 * @author Luc Girardin
 */
class MemoryVariable(
    override val name: String,
    override val dimensions: List<String>,
    override val shape: IntArray,
    /** The values, read in place by the operations of this module (never handed out: [read] copies). */
    internal val values: DoubleArray,
    private val attributes: Map<String, String> = emptyMap(),
) : ArrayVariable {
    init {
        require(values.size == shape.fold(1) { n, s -> n * s }) { "${values.size} values for a shape of ${shape.toList()}" }
    }

    override val chunkShape: IntArray get() = shape
    override fun attribute(name: String): String? = attributes[name]
    override val isTime: Boolean get() = false
    override val isString: Boolean get() = false

    override suspend fun read(selection: List<ArraySlice>?): DoubleArray {
        val s = selection ?: shape.map { ArraySlice.all(it) }
        return select(values, shape, s)
    }

    override suspend fun readTimes(selection: List<ArraySlice>?): Array<Instant?> = throw IllegalStateException("$name is not a time")

    override suspend fun readStrings(selection: List<ArraySlice>?): Array<String?> = throw IllegalStateException("$name is not a text")
}

/** The elements of [selection] of [values] (C order over [shape]), in C order. */
internal fun select(values: DoubleArray, shape: IntArray, selection: List<ArraySlice>): DoubleArray {
    require(selection.size == shape.size) { "A selection of ${selection.size} dimensions for ${shape.size}" }
    val counts = IntArray(shape.size) { selection[it].count }
    val n = counts.fold(1) { a, c -> a * c }
    val out = DoubleArray(n)
    if (n == 0) return out
    val strides = cStrides(shape)
    val last = shape.size - 1
    if (selection[last].step == 1) {
        // Runs along the last dimension copied at once
        val run = counts[last]
        val index = IntArray(shape.size)
        var i = 0
        while (i < n) {
            var offset = selection[last].start
            for (k in 0 until last) offset += selection[k][index[k]] * strides[k]
            values.copyInto(out, i, offset, offset + run)
            i += run
            var k = last - 1
            while (k >= 0) {
                if (++index[k] < counts[k]) break
                index[k] = 0
                k--
            }
        }
        return out
    }
    val index = IntArray(shape.size)
    for (i in 0 until n) {
        var offset = 0
        for (k in shape.indices) offset += selection[k][index[k]] * strides[k]
        out[i] = values[offset]
        // The next index, the last dimension fastest
        var k = shape.size - 1
        while (k >= 0) {
            if (++index[k] < counts[k]) break
            index[k] = 0
            k--
        }
    }
    return out
}

/**
 * A regular grid of [columns] × [rows] cells of longitudes and latitudes between [west], [south], [east] and [north]
 * (degrees), the dimensions [latitude] and [longitude]: the cells to [rasterize] rows into.
 */
fun RasterGrid.Companion.lonLat(
    west: Double, south: Double, east: Double, north: Double, columns: Int, rows: Int,
    latitude: String = "lat", longitude: String = "lon",
): RasterGrid.LonLat {
    require(columns >= 1 && rows >= 1 && east > west && north > south) { "A grid of $columns x $rows within $west, $south, $east, $north" }
    val dx = (east - west) / columns
    val dy = (north - south) / rows
    return RasterGrid.LonLat(latitude, longitude, DoubleArray(rows) { north - (it + 0.5) * dy }, DoubleArray(columns) { west + (it + 0.5) * dx })
}

/**
 * A regular grid of [columns] × [rows] cells of the projected coordinates of [crs] between [west], [south], [east] and
 * [north] (in its units, meters mostly: a grid of kilometres in Swiss LV95), the dimensions [x] and [y].
 */
fun RasterGrid.Companion.projected(
    crs: CoordinateSystem, west: Double, south: Double, east: Double, north: Double, columns: Int, rows: Int,
    x: String = "x", y: String = "y",
): RasterGrid.Projected {
    require(columns >= 1 && rows >= 1 && east > west && north > south) { "A grid of $columns x $rows within $west, $south, $east, $north" }
    val dx = (east - west) / columns
    val dy = (north - south) / rows
    return RasterGrid.Projected(x, y, DoubleArray(columns) { west + (it + 0.5) * dx }, DoubleArray(rows) { north - (it + 0.5) * dy }, crs)
}
