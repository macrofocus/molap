/*
 * Copyright (c) 2010 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.filter

/**
 * This interface represents the current state of a filter. A filter is to be understood in the broad sense and
 * not only related to user interactions.
 *
 * @param E the type of elements that can be filtered
 * @author Luc Girardin
 */
interface Filter<E> {
    /**
     * Indicates whether at least one element is currently filtered.
     *
     * @return true if at least one element is filtered, false otherwise.
     */
    val isActive: Boolean

    /**
     * Indicates whether a given element is filtered or not.
     *
     * @param element the element to be tested
     * @return true if the element is filtered, false otherwise
     */
    fun isFiltered(element: E): Boolean

    /**
     * Indicates whether a given element is filtered or not by the given locksmith.
     *
     * @param element the element to be tested
     * @param locksmith    the object used to filter the element
     * @return true if the element is filtered, false otherwise
     */
    fun isFilteredBy(element: E, locksmith: Any): Boolean

    /**
     * Returns the number of elements currently filtered.
     *
     * @return the number of filtered elements.
     */
    val filteredCount: Int

    /**
     * Tells [listener] of every change of the filter from now on.
     *
     * @param listener the SelectionListener
     */
    fun addFilterListener(listener: FilterListener<E>)

    /**
     * Tells [listener] of every change of the filter for as long as something else refers to it: the filter
     * alone does not keep it in memory.
     *
     * @param listener the SelectionListener
     */
    fun addWeakFilterListener(listener: FilterListener<E>)

    /**
     * Tells [listener] no more of the changes of the filter.
     *
     * @param listener the SelectionListener
     */
    fun removeFilterListener(listener: FilterListener<E>)

    /**
     * Tells no listener any more of the changes of the filter.
     */
    fun removeFilterListeners()

    /** Whether the filter can be changed. */
    val isEnabled: Boolean
}