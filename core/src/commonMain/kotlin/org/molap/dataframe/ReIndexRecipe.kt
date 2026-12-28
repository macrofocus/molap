/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.UniqueIndex

/**
 * Gives the keys of the rows and columns of a [ReIndexedDataFrame], which stand for those at the same place in the
 * original data frame.
 *
 * @author Luc Girardin
 */
interface ReIndexRecipe<R, C> {
    /** The keys of the rows, as many as the original data frame has and in the same order. */
    fun buildRowIndex(): UniqueIndex<R>
    /** The keys of the columns, as many as the original data frame has and in the same order. */
    fun buildColumnIndex(): UniqueIndex<C>
}