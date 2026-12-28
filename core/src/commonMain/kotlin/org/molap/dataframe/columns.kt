/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/** The column of the [values] computed from the object of the row, passed as an argument. */
inline fun <R, reified V> columnOf(noinline values: (R) -> V): Column<R, V> =
    Column(V::class, values)

/** The column of the [values] computed from the object of the row, as `this`: `column { name }`. */
inline fun <R, reified V> column(noinline values: R.() -> V) =
    Column(V::class, values)