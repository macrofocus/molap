/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.series

/**
 * A [Series] whose values can be changed.
 *
 * @author Luc Girardin
 */
interface MutableSeries<K, V> : Series<K, V> {
    /** Gives the [key] another [value]. */
    operator fun set(key: K, value: V)
}
