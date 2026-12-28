/*
 * Copyright (c) 2010 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.filter

/**
 * Defines the requirements for a filter that can change.
 *
 * @author Luc Girardin
 */
interface MutableFilter<E> : Filter<E> {
    override var isEnabled: Boolean
    /**
     * Filters the [element], or takes back that the [locksmith] did: it stays filtered as long as another one has it
     * so.
     */
    fun setFiltered(element: E, filtered: Boolean, locksmith: Any)
    /** Filters the [elements], or takes back that the [locksmith] did: those that another one has filtered stay so. */
    fun setFilteredIterable(elements: Iterable<E>, filtered: Boolean, locksmith: Any)
    /**
     * Filters the elements [filtered] and takes back, for those [unfiltered], that the [locksmith] did, in a single
     * change.
     */
    fun setFilteredState(filtered: Iterable<E>, unfiltered: Iterable<E>, locksmith: Any)
    /** Filters nothing any more, whoever filtered it. */
    fun clearFilter()
    /** Takes back all that the [locksmith] filtered; the elements that another one has filtered stay so. */
    fun clearFilterBy(locksmith: Any)
//    fun setEnabled(enabled: Boolean)
}