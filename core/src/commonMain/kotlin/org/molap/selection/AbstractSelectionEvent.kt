/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.selection


/**
 * The base of the events of a selection: which of the affected elements are now selected, and which are not, is asked
 * of its model.
 *
 * @author Luc Girardin
 */
abstract class AbstractSelectionEvent<E> : SelectionEvent<E> {
    override val selected: Iterable<E>
        get() = affected.filter { model.isSelected(it) }

    override val unselected: Iterable<E>
        get() = affected.filter { !model.isSelected(it) }
}