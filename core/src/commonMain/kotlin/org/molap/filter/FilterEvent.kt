/*
 * Copyright (c) 2010 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.filter

/**
 * An event that characterizes a change in the current filtering.
 *
 * @param E the type of elements that can be filtered
 * @author Luc Girardin
 */
interface FilterEvent<E> {
    /** The filter that changed. */
    val model: Filter<E>
    /** The elements that are now filtered. */
    val filtered: Iterable<E>
    /** The elements that no longer are filtered. */
    val unfiltered: Iterable<E>
}