/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

/**
 * Is told when the rows that a dimension shows change, and when the number of those selected does.
 *
 * @author Luc Girardin
 */
interface DimensionListener<R> {
    /** The rows that the dimension shows changed. */
    fun dimensionChanged(event: DimensionEvent<R>)
    /** The number of selected rows of the bins changed. */
    fun selectedCountChanged()
}