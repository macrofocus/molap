/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

import org.molap.dataframe.DataFrame
import kotlin.reflect.KClass

/**
 * Writes a data frame in some format, told of its column names, their types if it wants them, and its cells, row after
 * row.
 *
 * @author Luc Girardin
 */
interface DataFrameWriter {
    /** Starts the table, before its column names. */
    fun start()

    /** Writes the name of a column, the last one unless [hasMore]. */
    fun writeColumnName(name: String?, hasMore: Boolean)
    /** Whether the types of the columns are written too, by [writeType], in a row after the names. */
    fun includeType(): Boolean

    /** Writes the class of a column, the last one unless [hasMore]. */
    fun writeType(name: KClass<*>, hasMore: Boolean)

    /** Writes the [value] of a cell, whose row and column are given by their keys. */
    fun <R,C,V> writeCell(value: Any?, dataFrame: DataFrame<R,C,V>, rowKey: R, columnKey: C)

    /** Ends a cell, the last one of the row unless [hasMore]. */
    fun nextColumn(hasMore: Boolean)

    /** Ends a row, that of the column names and that of the types included. */
    fun nextRow()

    /** Ends the table and closes the output. */
    fun close()

//    fun setTimeZone(timeZone: TimeZone?)
}
