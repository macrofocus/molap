/*
 * Copyright (c) 2010 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.filter

/**
 * An event that characterizes a change in the current filter.
 *
 * @author Luc Girardin
 */
data class SimpleFilterEvent<E>(
    override val model: Filter<E>,
    override val filtered: Iterable<E>,
    override val unfiltered: Iterable<E>) :
    AbstractFilterEvent<E>() {
}