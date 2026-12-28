/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

/**
 * Is told when the result of a [Query] may have changed.
 *
 * @author Luc Girardin
 */
interface QueryListener {
    /** The result of the query may have changed. */
    fun queryChanged()
}