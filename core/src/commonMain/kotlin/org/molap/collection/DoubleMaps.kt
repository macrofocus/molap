/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.collection

/** Adds [adjustAmount] to the value of [key], or puts [putAmount] when it has none; the new value. */
internal fun <K> MutableMap<K, Double>.adjustOrPutValue(key: K, adjustAmount: Double, putAmount: Double): Double {
    val value = getOrPut(key) { putAmount - adjustAmount } + adjustAmount
    put(key, value)
    return value
}

/** Adds [amount] to the value of [key]; false when [key] has none. */
internal fun <K> MutableMap<K, Double>.adjustValue(key: K, amount: Double): Boolean {
    val value = get(key) ?: return false
    put(key, value + amount)
    return true
}
