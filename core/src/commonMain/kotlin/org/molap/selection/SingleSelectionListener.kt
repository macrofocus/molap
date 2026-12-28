/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.selection

import org.molap.platform.JsExportClass

/**
 * Told of the changes of a selection.
 *
 * @param E the type of elements that can be selected
 * @author Luc Girardin
 */
@JsExportClass
fun interface SingleSelectionListener<E> {
    /**
     * Called whenever the value of the selection changes.
     *
     * @param event the event that characterizes the change.
     */
    fun selectionChanged(event: SingleSelectionEvent<E>)
}