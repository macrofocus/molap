/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

/**
 * This raster at [indices] of its other dimensions in classes ([combine]): a value from `breaks[i]` (included) to
 * `breaks[i + 1]` (excluded) is `classes[i]`, the last interval including its upper bound too (terra's `classify` with
 * `right = FALSE, include.lowest = TRUE`, PostGIS's `ST_Reclass` with `[a-b)` and a last `[a-b]`); a value outside them,
 * or none, is none (NaN). Computed as it is read, in parallel.
 *
 * @param breaks the bounds of the intervals, ascending (at least two)
 * @param classes the value of each interval (one less than the [breaks]): by default 1, 2, 3...
 */
suspend fun Raster.classify(
    breaks: DoubleArray,
    classes: DoubleArray = DoubleArray(breaks.size - 1) { it + 1.0 },
    indices: Map<String, Int> = emptyMap(),
    name: String = variable.name,
    attributes: Map<String, String> = emptyMap(),
): Raster {
    require(breaks.size >= 2) { "${breaks.size} breaks: at least two" }
    require((1 until breaks.size).all { breaks[it] > breaks[it - 1] }) { "The breaks ascending: ${breaks.toList()}" }
    require(classes.size == breaks.size - 1) { "${classes.size} classes for ${breaks.size - 1} intervals" }
    val bounds = breaks.copyOf()
    val values = classes.copyOf()
    val last = bounds.size - 1
    fun classOf(v: Double): Double {
        // NaN fails every comparison: none
        if (!(v >= bounds[0] && v <= bounds[last])) return Double.NaN
        var i = 0
        while (i < last - 1 && v >= bounds[i + 1]) i++
        return values[i]
    }
    val kernel = CellKernel { inputs, bases, out, from, to ->
        val a = inputs[0]
        val base = bases[0]
        inBlocks(from, to) { start, end -> for (i in start until end) out[i] = classOf(a[base + i]) }
    }
    return combine(listOf(RasterInput(this, indices)), name, attributes, { classOf(it[0]) }, kernel)
}
