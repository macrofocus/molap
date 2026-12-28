/*
 * Copyright (c) 2022 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.UniqueIndex

/**
 * The rows of a data frame for which a function of their key is true, with all its columns.
 *
 * @author Luc Girardin
 */
class FilterDataFrame<R,C,V>(originalDataFrame: DataFrame<R,C,V>, rowFilter: (R) -> Boolean = { true }) : ReMappedDataFrame<R,C,V>(originalDataFrame, object : ReMappedRecipe<R,C> {
    override fun buildRowIndex(): UniqueIndex<R> {
        // the rows by address, in order: no lookup of their address, no boxing of the addresses kept
        val rows = originalDataFrame.rowIndex
        val toKeep = IntArrayList(rows.size)
        for (address in 0 until rows.size) {
            if (rowFilter.invoke(rows.getKey(address))) toKeep.add(address)
        }
        return rows.keepAddresses(toKeep.toIntArray())
    }

    override fun buildColumnIndex(): UniqueIndex<C> {
        return originalDataFrame.columnIndex
    }
}) {
}