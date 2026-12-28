/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.macrofocus.kts.geom.Envelope
import org.macrofocus.kts.index.ItemVisitor
import org.macrofocus.kts.index.hprtree.HPRtree
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * The envelopes of shapes (their indices; null for none) in the cells of a uniform grid over them, about as many cells
 * as shapes: a query of a small envelope (a point) looks into one cell or a few rather than down a tree. The shapes
 * over more than [MAX_CELLS] cells go to a Hilbert-packed R-tree instead, so that a few large ones do not fill the
 * grid. Read-only once built: queried by several threads at once.
 *
 * @author Luc Girardin
 */
internal class GridIndex(envelopes: Array<Envelope?>) {
    private val minXs = DoubleArray(envelopes.size)
    private val minYs = DoubleArray(envelopes.size)
    private val maxXs = DoubleArray(envelopes.size)
    private val maxYs = DoubleArray(envelopes.size)
    private val extent = Envelope()
    private val columns: Int
    private val rows: Int
    private val cellWidth: Double
    private val cellHeight: Double
    /** The shapes of the cell c (row by row) from offsets[c] until offsets[c + 1] in [items]. */
    private val offsets: IntArray
    private val items: IntArray
    private val large: HPRtree?

    /** The number of shapes. */
    val size: Int

    init {
        var n = 0
        for ((j, e) in envelopes.withIndex()) {
            if (e == null || e.isNull) continue
            minXs[j] = e.minX; minYs[j] = e.minY; maxXs[j] = e.maxX; maxYs[j] = e.maxY
            extent.expandToInclude(e)
            n++
        }
        size = n
        val w = extent.width
        val h = extent.height
        if (n == 0) {
            columns = 1; rows = 1
        } else if (w > 0 && h > 0) {
            val cell = sqrt(w * h / n)
            columns = ceil(w / cell).toInt().coerceIn(1, 2 * n)
            rows = ceil(h / cell).toInt().coerceIn(1, maxOf(1, 4 * n / columns))
        } else {
            columns = if (w > 0) n else 1
            rows = if (h > 0) n else 1
        }
        cellWidth = if (w > 0) w / columns else 1.0
        cellHeight = if (h > 0) h / rows else 1.0

        val counts = IntArray(columns * rows + 1)
        var tree: HPRtree? = null
        val inGrid = BooleanArray(envelopes.size)
        for ((j, e) in envelopes.withIndex()) {
            if (e == null || e.isNull) continue
            val c0 = column(e.minX); val c1 = column(e.maxX)
            val r0 = row(e.minY); val r1 = row(e.maxY)
            if ((c1 - c0 + 1).toLong() * (r1 - r0 + 1) > MAX_CELLS) {
                (tree ?: HPRtree().also { tree = it }).insert(e, j)
                continue
            }
            inGrid[j] = true
            for (r in r0..r1) for (c in c0..c1) counts[r * columns + c + 1]++
        }
        for (c in 1 until counts.size) counts[c] += counts[c - 1]
        offsets = counts
        items = IntArray(counts[counts.size - 1])
        val next = counts.copyOf(counts.size - 1)
        for (j in envelopes.indices) {
            if (!inGrid[j]) continue
            for (r in row(minYs[j])..row(maxYs[j])) for (c in column(minXs[j])..column(maxXs[j])) items[next[r * columns + c]++] = j
        }
        large = tree?.also { it.build() }
    }

    private fun column(x: Double): Int = ((x - extent.minX) / cellWidth).toInt().coerceIn(0, columns - 1)
    private fun row(y: Double): Int = ((y - extent.minY) / cellHeight).toInt().coerceIn(0, rows - 1)

    /** The shapes whose envelopes intersect the box (bounds included), each once, into [result] (in no given order). */
    fun query(minX: Double, maxX: Double, minY: Double, maxY: Double, result: IntArrayList) {
        if (size == 0 || maxX < extent.minX || minX > extent.maxX || maxY < extent.minY || minY > extent.maxY) return
        val c0 = column(minX); val c1 = column(maxX)
        val r0 = row(minY); val r1 = row(maxY)
        for (r in r0..r1) for (c in c0..c1) {
            val cell = r * columns + c
            for (k in offsets[cell] until offsets[cell + 1]) {
                val j = items[k]
                if (maxXs[j] < minX || minXs[j] > maxX || maxYs[j] < minY || minYs[j] > maxY) continue
                // a shape over several cells of the box: kept in the first of them only
                if ((c == c0 || c == column(minXs[j])) && (r == r0 || r == row(minYs[j]))) result.add(j)
            }
        }
        large?.query(Envelope(minX, maxX, minY, maxY), object : ItemVisitor {
            override fun visitItem(item: Any?) = result.add(item as Int)
        })
    }

    fun query(e: Envelope, result: IntArrayList) = query(e.minX, e.maxX, e.minY, e.maxY, result)

    private companion object {
        /** The most cells a shape is put in; those over more go to the tree. */
        const val MAX_CELLS = 16L
    }
}
