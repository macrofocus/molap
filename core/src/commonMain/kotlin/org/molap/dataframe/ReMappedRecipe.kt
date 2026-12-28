/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.UniqueIndex

/**
 * Gives the rows and columns that a [ReMappedDataFrame] has of its original data frame, by their keys there.
 *
 * @author Luc Girardin
 */
interface ReMappedRecipe<R, C> {
    /** The keys of the rows shown, in their order. */
    fun buildRowIndex(): UniqueIndex<R>
    /** The keys of the columns shown, in their order. */
    fun buildColumnIndex(): UniqueIndex<C>
}