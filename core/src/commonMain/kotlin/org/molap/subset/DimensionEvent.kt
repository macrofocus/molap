/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

/**
 * A change of the rows that a dimension shows: those now [filtered] and those no longer ([unfiltered]).
 *
 * @author Luc Girardin
 */
class DimensionEvent<R>(dimension: Dimension<R>, filtered: Iterable<R>?, unfiltered: Iterable<R>?) {
    private val dimension: Dimension<R>
    /** The rows that are now left out, null if they are not known. */
    val filtered: Iterable<R>?
    /** The rows that are now kept, null if they are not known. */
    val unfiltered: Iterable<R>?
    /** The dimension that changed. */
    fun getDimension(): Dimension<R> {
        return dimension
    }

    init {
        this.dimension = dimension
        this.filtered = filtered
        this.unfiltered = unfiltered
    }
}