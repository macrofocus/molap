/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

internal actual val longsAreObjects: Boolean = false

// the JIT runs the sums of a block in lanes at once
internal actual val reductionsInBlocks: Boolean = true

internal actual fun highBits(value: Double): Int = (value.toRawBits() ushr 32).toInt()

internal actual fun lowBits(value: Double): Int = value.toRawBits().toInt()
