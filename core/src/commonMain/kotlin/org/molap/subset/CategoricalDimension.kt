/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

/**
 * A dimension whose bins are the categories of a column.
 *
 * @author Luc Girardin
 */
interface CategoricalDimension<Row, Column, Bin> : SingleBinningDimension<Row, Bin> {
    /** Whether the [bin] is one of the dimension. */
    fun containsBin(bin: Bin): Boolean
}