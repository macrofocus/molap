/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.selection

import org.molap.platform.JsExportClass

/**
 * This interface represents the current state of a selection. A selection is to be understood in the broad sense and
 * not only related to user interactions.
 *
 * @param E the type of elements that can be selected
 * @author Luc Girardin
 */
@JsExportClass
interface Selection<E> : Iterable<E> {
    /**
     * Indicates whether at least one element is currently selected.
     *
     * @return true if at least one element is selected, false otherwise.
     */
    val isActive: Boolean

    /**
     * Indicates whether a given element is selected or not.
     *
     * @param element the element to be tested
     * @return true if the element is selected, false otherwise
     */
    fun isSelected(element: E?): Boolean

    /**
     * Returns the selected elements as a Set.
     *
     * @return the Set of selected elements.
     */
    val selectedSet: Set<E>

    /**
     * Returns the number of elements currently selected.
     *
     * @return the number of selected elements.
     */
    val selectedCount: Int

    /**
     * Tells [listener] of every change of the selection from now on.
     *
     * @param listener the SelectionListener
     */
    fun addSelectionListener(listener: SelectionListener<E>)

    /**
     * Tells [listener] of every change of the selection for as long as something else refers to it: the selection
     * alone does not keep it in memory.
     *
     * @param listener the SelectionListener
     */
    fun addWeakSelectionListener(listener: SelectionListener<E>)

    /**
     * Tells [listener] no more of the changes of the selection.
     *
     * @param listener the SelectionListener
     */
    fun removeSelectionListener(listener: SelectionListener<E>)

    /**
     * Tells no listener any more of the changes of the selection.
     */
    fun removeSelectionListeners()
    /** Whether the selection can be changed. */
    val isEnabled: Boolean
}