/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.selection

/**
 * What the implementations of [MutableSelection] have in common.
 *
 * @author Luc Girardin
 */
abstract class AbstractMutableSelection<E> : AbstractSelection<E>(), MutableSelection<E> {
    override var isEnabled: Boolean
        get() = super.isEnabled
        set(value) {super.isEnabled = value}
}