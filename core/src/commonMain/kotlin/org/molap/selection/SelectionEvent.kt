/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.selection

/**
 * An event that characterizes a change in the current selection.
 *
 * @param E the type of elements that can be selected
 * @author Luc Girardin
 */
interface SelectionEvent<E> {
    /** The selection that changed. */
    val model: Selection<E>
    /** Whether the [element] is now selected and was not, or the other way round. */
    fun isAffected(element: E): Boolean
    /** The elements that are now selected and were not, and the other way round. */
    val affected: Iterable<E>
    /** The elements that are now selected and were not. */
    val selected: Iterable<E>
    /** The elements that no longer are selected. */
    val unselected: Iterable<E>
}