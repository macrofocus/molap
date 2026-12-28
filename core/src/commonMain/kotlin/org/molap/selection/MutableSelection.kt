/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.selection

import org.molap.platform.JsExportClass

/**
 * Defines the requirements for a selection that can change.
 *
 * @author Luc Girardin
 */
@JsExportClass
interface MutableSelection<E> : Selection<E> {
    override var isEnabled: Boolean

    /**
     * Deselects everything. The listeners are told if anything was selected.
     *
     * @return true, if the set of selected elements was changed.
     */
    fun clearSelection(): Boolean
    /** Selects the [element] alone. */
    fun setSelectedElement(element: E)
    /** Selects the [element] or deselects it, the others staying as they are. */
    fun setSelectedState(element: E, selected: Boolean)

    /**
     * Set the selection state.
     *
     * @param elements the elements to change
     * @param selected true to have the elements selected, false otherwise
     *
     * @return true, if the set of selected elements was changed.
     */
    fun setSelectedIterableState(elements: Iterable<E>, selected: Boolean): Boolean

    /**
     * Set the selection state.
     *
     * @param selected true to have the elements selected, false otherwise
     * @param elements the elements to change
     *
     * @return true, if the set of selected elements was changed.
     */
    fun setSelectedElementsState(selected: Boolean, vararg elements: E): Boolean
    /** Selects these [elements] alone. */
    fun setSelectedElements(vararg elements: E)
    /** Selects these [elements] alone. */
    fun setSelectedIterable(elements: Iterable<E>)
}