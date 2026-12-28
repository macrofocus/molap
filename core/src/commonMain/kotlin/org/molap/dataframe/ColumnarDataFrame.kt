/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/**
 * A data frame that reads the values of a column for a range of rows at once, faster than cell by cell
 * ([DataFrame.getValueAt]): the column looked up once, the rows by their address (their position, from 0 until the
 * number of rows). Used by the writers of files (Parquet), which read every value of every column.
 *
 * @author Luc Girardin
 */
interface ColumnarDataFrame<Column> {
    /**
     * Copies the values of [column] at the rows [from] until [to] into [into], from its index 0. False if it cannot for
     * that column (a calculated one): the values are then read cell by cell.
     */
    fun readColumn(column: Column, from: Int, to: Int, into: Array<Any?>): Boolean

    /**
     * Copies the values of [column] at the rows [from] until [to] into [into] as doubles, null as NaN, from its index 0,
     * without boxing them. False if it cannot for that column (not numbers, or not held unboxed): the values are then
     * read by [readColumn] or cell by cell (see [readColumnAsDoubles]).
     */
    fun readDoubles(column: Column, from: Int, to: Int, into: DoubleArray): Boolean = false
}
