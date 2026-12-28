/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.khronos.webgl.Float64Array
import org.khronos.webgl.Int32Array
import org.khronos.webgl.get
import org.khronos.webgl.set

// a Long is an object in Kotlin/JS: the bits of a double read through a typed array over the same buffer instead
internal actual val longsAreObjects: Boolean = true

// not measured in JS: as in Wasm, where it was slower
internal actual val reductionsInBlocks: Boolean = false

private val float64 = Float64Array(1)
private val int32 = Int32Array(float64.buffer)

// the typed arrays are in the byte order of the machine, little-endian on every platform JavaScript runs on
internal actual fun highBits(value: Double): Int {
    float64[0] = value
    return int32[1]
}

internal actual fun lowBits(value: Double): Int {
    float64[0] = value
    return int32[0]
}
