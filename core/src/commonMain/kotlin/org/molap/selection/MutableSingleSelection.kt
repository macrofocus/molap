/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.selection

import org.molap.platform.JsExportClass

/**
 * Defines the requirements for a single selection that can change.
 *
 * @author Luc Girardin
 */
@JsExportClass
interface MutableSingleSelection<E> : SingleSelection<E>, MutableSelection<E> {
    /**
     * Whether the selection can be changed, as [MutableSelection.isEnabled]: declared again so that the TypeScript
     * declarations of the two interfaces it extends agree (one readonly, the other not).
     */
    override var isEnabled: Boolean

    /**
     * Change the selection to the given element.
     *
     * @param element the element to replace the current selection.
     */
    override var selected: E?
}