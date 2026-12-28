/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.DataFrame
import org.molap.dataframe.columnSlice

/**
 * Tells whether the [column] of a dimension was taken away: the unfiltered data frame listed it since the dimension was
 * made, and no longer does (also when a view, as those of `select` and `remove`, only hides it from then on). A column
 * never listed may be read all the same, hidden by such a view: it was taken away once it can no longer be. One that
 * could never be read is misspelt: it is to fail when read, rather than to leave no row out.
 *
 * @author Luc Girardin
 */
internal class ColumnPresence<Column>(private val dataFrame: SubsetDataFrame<*, Column, *>, private val column: Column) {
    private var wasListed = false
    private var wasRead = false

    val isGone: Boolean
        get() {
            if (dataFrame.unfilteredDataFrame.columnIndex.contains(column)) {
                wasListed = true
                return false
            }
            if (wasListed) return true
            val isRead = canBeRead(dataFrame.unfilteredDataFrame)
            // Without a row nothing was read yet
            if (isRead && dataFrame.unfilteredDataFrame.rowCount > 0) wasRead = true
            return wasRead && !isRead
        }

    /** Whether the [column], not listed, gives its first value, or when there is no row, what a range reads all the same. */
    private fun <Row> canBeRead(dataFrame: DataFrame<Row, Column, *>): Boolean = try {
        if (dataFrame.rowCount > 0) {
            dataFrame.getValueAt(dataFrame.getRowKey(0), column)
        } else {
            dataFrame.columnSlice(column) ?: dataFrame.getColumn(column)
            dataFrame.getColumnClass(column)
        }
        true
    } catch (e: Exception) {
        false
    }

    init {
        isGone
    }
}
