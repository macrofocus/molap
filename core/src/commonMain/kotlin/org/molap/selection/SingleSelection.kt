/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.selection

import org.molap.platform.JsExportClass

/**
 * This interface constrains the selection to be restricted to a single element.
 *
 * @param E the type of elements that can be selected
 * @author Luc Girardin
 */
@JsExportClass
interface SingleSelection<E> : Selection<E> {
    /** The element selected, null if none is. */
    val selected: E?
    /** Has the [listener] told of the changes of the selection. */
    fun addSingleSelectionListener(listener: SingleSelectionListener<E>)
    /** Has the [listener] told of the changes of the selection for as long as something else refers to it. */
    fun addWeakSingleSelectionListener(listener: SingleSelectionListener<E>)
    /** No longer tells the [listener]. */
    fun removeSingleSelectionListener(listener: SingleSelectionListener<E>)
}