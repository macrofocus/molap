/*
 * Copyright (c) 2024 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.importer

import kotlin.reflect.KClass

/**
 * Reads a table cell by cell, row after row, with the names and classes of its columns; [rowCount] is -1 when it is not
 * known before the end.
 *
 * @author Luc Girardin
 */
interface DataFrameReader {
    /** The name of the [column], from 0. */
    fun getColumnName(column: Int): Any?

    /** The class of the values of the [column], from 0. */
    fun getClass(column: Int): KClass<*>

    /** The number of columns. */
    val columnCount: Int

    /** The number of rows, -1 when it is not known before the end. */
    val rowCount: Int

    /** Goes to the next row. */
    fun nextRow()

    /** Reads the next value of the row. */
    fun nextColumn(): Any?

    /** Whether there is another row. */
    fun hasMoreRow(): Boolean

    /** Whether there is another value in the row. */
    fun hasMoreColumn(): Boolean

    /** Ends the reading, and closes what is read. */
    fun close()

    /** The line of the text that is being read, -1 when it is not known. */
    val lineNumber: Int

    /** The row that is being read. */
    val row: Int

    /** The column that is being read. */
    val column: Int

    /** Whether the table gives the classes of its columns, which then need not be found. */
    val isHasClassHeader: Boolean
}
