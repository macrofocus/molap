/*
 * Copyright (c) 2025 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/**
 * Defines the columns of a [MapDataFrame], each by a function of the objects of the map.
 *
 * @author Luc Girardin
 */
class MapDataFrameBuilder<R,M,C>(
    private val rows: Map<R,M>
) {
    /** The columns defined so far, by their key. */
    val columns = mutableMapOf<C, Column<M, Any?>>()

    /** Defines the column of this key, whose value is computed from the object of the row: `"name" to { name }`. */
    inline infix fun <reified V> C.to(noinline values: M.() -> V) {
        // Optional: make column() return Column<M, Any?> should this cast ever become a problem
        columns[this] = column<M,V>(values)
    }

    /** The data frame of the columns defined. */
    fun build(): MapDataFrame<R, M, C, Any?> {
        return MapDataFrame(rows, columns)
    }
}