/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.MultiKey

/**
 * Defines the requirements for a data frame that can change.
 *
 * @author Luc Girardin
 */
interface MutableDataFrame<R, C, V> : DataFrame<R, C, V> {
    /**
     * Gives [row] another value in [column].
     *
     * @param row the key of the row
     * @param column the key of the column
     * @param value the new value
     */
    fun setValueAt(row: R, column: C, value: V)

    /**
     * Returns a new data frame reindexed using the values coming from the specified column. Of the rows of the same value,
     * the first is kept.
     *
     * @param column the column to use for the label values
     * @return the reindexed data frame.
     */
    fun reindexRowsUsingColumn(column: C): MutableDataFrame<V, C, V>?

    /**
     * Returns a new data frame reindexed using the values coming from the specified columns.
     *
     * @param rows the columns to use for the label values
     * @return the reindexed data frame.
     */
    fun reindexRowsUsingColumns(vararg rows: C): MutableDataFrame<MultiKey?, C, V>?
}
