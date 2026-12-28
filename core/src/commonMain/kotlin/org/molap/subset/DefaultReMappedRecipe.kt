/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.dataframe.DataFrame
import org.molap.dataframe.ReMappedRecipe
import org.molap.index.UniqueIndex

/**
 * All the rows and columns of a data frame, as they are.
 *
 * @author Luc Girardin
 */
internal class DefaultReMappedRecipe<Row, Column, Value>(private val dataFrame: DataFrame<Row, Column, Value>) : ReMappedRecipe<Row, Column> {
    override fun buildRowIndex(): UniqueIndex<Row> {
        return dataFrame.rowIndex
    }

    override fun buildColumnIndex(): UniqueIndex<Column> {
        return dataFrame.columnIndex
    }
}