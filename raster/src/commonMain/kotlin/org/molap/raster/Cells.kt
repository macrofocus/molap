/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import org.molap.array.cStrides
import org.molap.dataframe.InternalMolapApi
import org.molap.dataframe.inBlocksOfRows
import org.molap.dataframe.mapInParallel

/**
 * The values of the cells of a slice of a raster held in memory ([MemoryVariable]), read where they are: the cell at
 * [row] and [column] of the image of the grid (from the north, from the west) is
 * `values[base + rowIndex[row] * rowStride + columnIndex[column] * columnStride]`.
 *
 * @author Luc Girardin
 */
internal class DirectCells(
    val values: DoubleArray,
    val base: Int,
    val rowStride: Int,
    val columnStride: Int,
    val rowIndex: IntArray,
    val columnIndex: IntArray,
) {
    /** Whether the cells of a row of the image lie one after the other in [values], from [rowStart]. */
    val rowsContiguous: Boolean = columnStride == 1 && columnIndex.indices.all { columnIndex[it] == it }

    /** Where the row of the image [row] starts in [values] (its first column). */
    fun rowStart(row: Int): Int = base + rowIndex[row] * rowStride + columnIndex[0] * columnStride

    operator fun get(row: Int, column: Int): Double = values[base + rowIndex[row] * rowStride + columnIndex[column] * columnStride]
}

/** The cells of this raster at [indices] of its other dimensions where they are, when it is held in memory; else null. */
internal fun Raster.direct(indices: Map<String, Int>): DirectCells? {
    val v = variable as? MemoryVariable ?: return null
    val strides = cStrides(v.shape)
    var base = 0
    var rowStride = 0
    var columnStride = 0
    for ((k, d) in v.dimensions.withIndex()) {
        when (d) {
            grid.rowDimension -> rowStride = strides[k]
            grid.columnDimension -> columnStride = strides[k]
            else -> base += (indices[d] ?: 0).coerceIn(0, v.shape[k] - 1) * strides[k]
        }
    }
    return DirectCells(v.values, base, rowStride, columnStride, grid.rowIndex, grid.columnIndex)
}

/**
 * [work] over the indices from 0 until [n] in chunks of at least [minimum] indices (at most [most] chunks), computed in
 * parallel where [mapInParallel] is (the JVM), one after the other elsewhere; the results of the chunks in their order.
 * For the loops of this module over cells, rows or geometries whose iterations are independent; never for a function given
 * by the caller. The loops within [work] are run [inBlocks].
 */
internal fun <R> inParallel(n: Int, minimum: Int, most: Int = 256, work: (from: Int, to: Int) -> R): List<R> {
    if (n <= minimum) return listOf(work(0, n))
    val chunks = minOf(most, (n + minimum - 1) / minimum)
    val size = (n + chunks - 1) / chunks
    return (0 until n step size).toList().mapInParallel { from -> work(from, minOf(n, from + size)) }
}

/**
 * [block] called with the bounds of each [size] indices from [from] until [to]: a loop called often, which a JIT compiles
 * within its first calls, those by one thread at a time ([inBlocksOfRows]).
 */
@OptIn(InternalMolapApi::class)
internal fun inBlocks(from: Int, to: Int, size: Int = CELLS_BLOCK, block: (from: Int, to: Int) -> Unit) = inBlocksOfRows(from, to, size, block)

private const val CELLS_BLOCK = 1024

/**
 * A list of ints growing as they are added, without boxing them.
 *
 * @author Luc Girardin
 */
internal class IntBuffer(capacity: Int = 16) {
    private var values = IntArray(capacity)
    var size = 0
        private set

    fun add(v: Int) {
        if (size == values.size) values = values.copyOf(maxOf(16, size * 2))
        values[size++] = v
    }

    fun toArray(): IntArray = values.copyOf(size)
}

/**
 * A list of doubles growing as they are added, without boxing them.
 *
 * @author Luc Girardin
 */
internal class DoubleBuffer(capacity: Int = 16) {
    private var values = DoubleArray(capacity)
    var size = 0
        private set

    fun add(v: Double) {
        if (size == values.size) values = values.copyOf(maxOf(16, size * 2))
        values[size++] = v
    }

    fun toArray(): DoubleArray = values.copyOf(size)
}
