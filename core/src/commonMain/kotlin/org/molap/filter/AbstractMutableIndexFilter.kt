/*
 * Copyright (c) 2017 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.filter

import org.molap.index.Index

/**
 * The base of the filters that are set from an index; it is active when it filters at least one element.
 *
 * @author Luc Girardin
 */
abstract class AbstractMutableIndexFilter<E> constructor() : AbstractFilter<E>(), MutableIndexFilter<E> {
    override var filteredCount: Int = 0
    /** The elements that are not filtered, null if the filter was not set yet. */
    protected var index: Index<E>? = null
    override val isActive: Boolean
        get() {
            return filteredCount > 0
        }

    override fun setIndex(index: Index<E>, filtered: Iterable<E>, unfiltered: Iterable<E>, filteredCount: Int) {
        this.index = index
        this.filteredCount = filteredCount
        notifyFilteredChanged(SimpleFilterEvent(this, filtered, unfiltered))
    }
}