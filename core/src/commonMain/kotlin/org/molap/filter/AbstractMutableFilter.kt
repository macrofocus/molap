/*
 * Copyright (c) 2010 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.filter

/**
 * What the implementations of [MutableFilter] have in common.
 *
 * @author Luc Girardin
 */
abstract class AbstractMutableFilter<E> : AbstractFilter<E>(), MutableFilter<E> {
    override var isEnabled: Boolean = true
        get() = field
        set(enabled) {if (!enabled) {
            if (isActive) {
                clearFilter()
            }
        }
            super<AbstractFilter>.isEnabled = enabled
        }
}