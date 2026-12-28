/*
 * Copyright (c) 2017 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.filter

import org.molap.index.Index

/**
 * A filter set at once from an index of its elements, with those that are now filtered and those that no longer are.
 *
 * @author Luc Girardin
 */
interface MutableIndexFilter<E> : MutableFilter<E> {
    /** The filter that the elements are filtered one by one with, if there is one. */
    val inputFilter: MutableFilter<E>?
    /**
     * Sets the elements that are not filtered, the [index], with those that are now [filtered] and those that no longer
     * are ([unfiltered]), [filteredCount] elements being filtered in all.
     */
    fun setIndex(index: Index<E>, filtered: Iterable<E>, unfiltered: Iterable<E>, filteredCount: Int)
}