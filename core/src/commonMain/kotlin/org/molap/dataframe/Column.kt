/*
 * Copyright (c) 2025 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.reflect.KClass

/**
 * A column computed from the objects that the rows are: its class, and the function that gives the value of a row.
 *
 * @author Luc Girardin
 */
class Column<R, out V>(
    val type: KClass<*>,
    val values: (R) -> V
) {
    /** The value of the [row]. */
    operator fun get(row: R): V = values(row)
}