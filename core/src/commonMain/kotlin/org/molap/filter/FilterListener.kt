/*
 * Copyright (c) 2010 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.filter

/**
 * Told of the changes of a filter.
 *
 * @param E the type of elements that can be filtered.
 * @author Luc Girardin
 */
interface FilterListener<E> {
    /**
     * Called whenever the value of the filter changes.
     *
     * @param event the event that characterizes the change.
     */
    fun filterChanged(event: FilterEvent<E>)
}