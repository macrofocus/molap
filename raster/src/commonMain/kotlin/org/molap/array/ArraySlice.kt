/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.array

/**
 * The indices start, start + step, ... below stop of a dimension.
 *
 * @author Luc Girardin
 */
data class ArraySlice(val start: Int, val stop: Int, val step: Int = 1) {
    init {
        require(step >= 1) { "Step $step" }
        require(start >= 0) { "Start $start" }
    }

    /** The number of indices selected. */
    val count: Int get() = if (stop <= start) 0 else (stop - start + step - 1) / step

    /** The index that the [i]-th one selected has, from 0. */
    operator fun get(i: Int): Int = start + i * step

    companion object {
        /** All the indices of a dimension of this [size]. */
        fun all(size: Int): ArraySlice = ArraySlice(0, size)
        /** The index [i] alone. */
        fun index(i: Int): ArraySlice = ArraySlice(i, i + 1)
    }
}

/** The strides of an array of [shape] in C order (the last dimension varying fastest). */
internal fun cStrides(shape: IntArray): IntArray {
    val strides = IntArray(shape.size)
    var stride = 1
    for (k in shape.indices.reversed()) {
        strides[k] = stride
        stride *= shape[k]
    }
    return strides
}
