/*
 * Copyright (c) 2025 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/**
 * Defines the columns of a [ListDataFrame], each by a function of the objects that are its rows.
 *
 * @author Luc Girardin
 */
class ListDataFrameBuilder<R,C>(
    private val rows: List<R>
) {
    /** The columns defined so far, by their key. */
    val columns = mutableMapOf<C, Column<R, Any?>>()

    /** Defines the column [name], whose value is computed from the object of the row. */
    inline fun <reified V> column(name: C, noinline values: (R) -> V) {
        // Optional: make column() return Column<R, Any?> should this cast ever become a problem
        columns[name] = column<R,V>(values)
    }

    /** Defines the column of this key, whose value is computed from the object of the row: `"name" to { name }`. */
    inline infix fun <reified V> C.to(noinline values: R.() -> V) {
        // Optional: make column() return Column<R, Any?> should this cast ever become a problem
        columns[this] = column<R,V>(values)
    }

    /** The data frame of the columns defined. */
    fun build(): ListDataFrame<R, C, Any?> {
        return ListDataFrame(rows, columns)
    }
}