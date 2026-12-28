/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

internal actual val longsAreObjects: Boolean = false

// measured 1.5 to 4 times slower than one pass (ReductionBenchmark, 2026-12-16)
internal actual val reductionsInBlocks: Boolean = false

internal actual fun highBits(value: Double): Int = (value.toRawBits() ushr 32).toInt()

internal actual fun lowBits(value: Double): Int = value.toRawBits().toInt()
